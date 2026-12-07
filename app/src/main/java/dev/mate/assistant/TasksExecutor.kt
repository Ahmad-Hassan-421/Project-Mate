package dev.mate.assistant

import android.content.Context
import androidx.room.withTransaction
import dev.mate.commands.*
import dev.mate.dag.DagBuilder
import dev.mate.dag.DagValidator
import dev.mate.tools.JsonCodec
import dev.mate.tools.ScheduledExecutionMode
import java.time.ZoneId

/** Executes local Reminders, Notes, and Routines against MateTasksStore. */
internal class TasksExecutor(private val app: MateApp) {
    private val dao get() = app.tasksStore.tasks()

    suspend fun handleScheduledChain(command: AgentCommand.ScheduledChain, conversationApp: String? = null,
        requestedAt: Long = System.currentTimeMillis(),
        executionMode: ScheduledExecutionMode = ScheduledExecutionMode.RUN_QUIETLY,
        deadlineMinutes: Int? = null,
        replacing: ScheduledChainEntity? = null
    ): Reply {
        val zone = ZoneId.systemDefault()
        val triggerAt = if (command.timeSpec.isBlank() && replacing != null) replacing.triggerAtMs
            else ReminderScheduler.parseTimeSpec(command.timeSpec, requestedAt, zone)
        if (triggerAt <= requestedAt) {
            return Reply("Specify a valid time like ‘at 3:00 pm’ or ‘in 15 minutes’.", false)
        }
        val steps = command.stepsRaw.map(String::trim).filter(String::isNotBlank)
        val stored = replacing?.takeIf { steps.isEmpty() }
        val commands = stored?.let { ScheduledPayload.decode(it.stepsRaw) } ?: AgentParser.parseChainSteps(steps)
        if (commands.isEmpty() || commands.size > DagValidator.MAX_NODES) {
            return Reply("A scheduled workflow needs 1 to ${DagValidator.MAX_NODES} supported commands.", false)
        }
        var explicitApp: String? = null
        val parsed = commands.map { step ->
            if (!ScheduledPayload.isSupported(step)) return Reply("That step needs interaction or is unsupported in a scheduled task.", false)
            if (step is AgentCommand.Open) explicitApp = step.name
            if (step is AgentCommand.Communicate && stored == null) {
                val name = step.app ?: explicitApp ?: CommunicationPolicy.appPackage(conversationApp)
                    ?: app.preferences.defaultMessagingApp.ifBlank { return Reply("Which app should I use? Say ‘Open WhatsApp and send…’ to schedule it.", false) }
                val pkg = CommunicationPolicy.appPackage(name)
                    ?: return Reply("Scheduled messaging supports WhatsApp. Name it explicitly to continue.", false)
                if (!CommunicationPolicy.validRequest(step)) return Reply("Specify one recipient and the exact message.", false)
                val labels = ContactPickerRepository.suggestedNames(app, step.recipient)
                val resolved = when {
                    labels.isEmpty() -> step.recipient
                    labels.size == 1 && CommunicationPolicy.exactRecipients(step.recipient, labels).size == 1 -> labels.single()
                    labels.distinctBy(CommunicationPolicy::recipientKey).size != labels.size ->
                        return Reply("Several contacts share that name. Use a distinct contact name in WhatsApp.", false)
                    else -> MateControls.active?.chooseWhatsAppRecipient(step.recipient, labels.take(6))
                        ?: return Reply("Choose the exact WhatsApp recipient before scheduling. No task was created.", false)
                }
                step.copy(app = pkg, recipient = resolved)
            } else step
        }
        val title = parsed.joinToString(" → ") { step ->
            when (step) {
                is AgentCommand.Open -> "Open ${step.name}"
                is AgentCommand.Communicate -> "${step.kind.name} ${step.recipient} via WhatsApp"
                is AgentCommand.Ban -> "${if (step.action == "remove") "Unban" else "Ban"} ${step.target}"
                else -> step.javaClass.simpleName
            }
        }.take(100)
        val entity = ScheduledChainEntity(
            title = stored?.title ?: title,
            stepsRaw = stored?.stepsRaw ?: ScheduledPayload.encode(steps, parsed),
            triggerAtMs = triggerAt,
            timeZone = zone.id,
            status = "Scheduled",
            createdAt = requestedAt,
            executionMode = executionMode.name,
            expiresAtMs = (deadlineMinutes ?: 15.takeIf { ScheduledPayload.hasOutgoingAction(parsed) })
                ?.let { triggerAt + it.coerceIn(1, 120) * 60_000L } ?: 0L
        )
        app.orchestrator.ensureToolsRegistered()
        if (replacing != null) return ScheduledMissionEditor(app).replace(replacing, entity, parsed)
        val id = app.tasksStore.withTransaction {
            val chainId = dao.insertChain(entity)
            val dag = DagBuilder.fromCommands(
                graphId = "chain-$chainId",
                title = title,
                commands = parsed,
                reasonerV2 = app.auton.reasonerV2,
                registry = app.auton.toolRegistry
            )
            RoomDagStoreAdapter(app).saveGraphWithChain(dag, scheduledChainId = chainId)
            chainId
        }
        val alarm = ReminderScheduler.scheduleChain(app, entity.copy(id = id))
        val whenLabel = ReminderScheduler.formatTrigger(triggerAt, zone)
        val expiry = entity.expiresAtMs.takeIf { it > 0L }
            ?.let { " The execution deadline is ${ReminderScheduler.formatTrigger(it, zone)}." }.orEmpty()
        return Reply("Scheduled for $whenLabel. ${executionMode.label}. ${alarm.description}$expiry", ExecutionOutcome.SCHEDULED)
    }

    suspend fun handleScheduledBatch(
        command: AgentCommand.ScheduledBatch,
        conversationApp: String? = null,
        requestedAt: Long = System.currentTimeMillis(),
        executionMode: ScheduledExecutionMode = ScheduledExecutionMode.RUN_QUIETLY,
        deadlineMinutes: Int? = null
    ): Reply {
        val bodies = mutableListOf<String>()
        val outcomes = mutableListOf<ExecutionOutcome>()
        for (chain in command.chains) {
            val r = handleScheduledChain(chain, conversationApp, requestedAt, executionMode, deadlineMinutes)
            bodies += r.body
            outcomes += r.outcome
        }
        val outcome = outcomes.distinct().singleOrNull()
            ?: if (ExecutionOutcome.SCHEDULED in outcomes) ExecutionOutcome.PARTIALLY_COMPLETED else ExecutionOutcome.FAILED
        return Reply(bodies.joinToString("\n"), outcome)
    }

    suspend fun handleReminder(command: AgentCommand.Reminder): Reply {
        return when (command.action) {
            "list" -> {
                val active = dao.activeReminders()
                if (active.isEmpty()) Reply("You have no active reminders.")
                else Reply(active.take(6).joinToString(". ") {
                    val whenText = ReminderScheduler.formatTrigger(it.triggerAtMs)
                    if (it.triggerAtMs > 0L) "${it.title} ($whenText)" else it.title
                } + ".")
            }
            "complete", "delete" -> {
                val q = command.text?.trim().orEmpty()
                if (q.isBlank()) return Reply("Specify which reminder to ${command.action}.", false)
                val active = dao.activeReminders()
                val matches = active.filter { it.title.contains(q, ignoreCase = true) }
                val match = matches.singleOrNull { it.title.equals(q, true) } ?: matches.singleOrNull()
                    ?: return Reply(if (matches.isEmpty()) "No active reminder matched “$q”." else "Multiple reminders matched “$q”. Be more specific.", false)
                ReminderScheduler.cancel(app, match.id)
                if (command.action == "complete") {
                    dao.setReminderCompleted(match.id, true)
                    dao.completeCommitmentsBySource("reminder:${match.id}", System.currentTimeMillis())
                    Reply("Marked reminder “${match.title}” as done.")
                } else {
                    dao.deleteReminder(match.id)
                    app.autonomy.recordAudit(
                        toolId = "tasks.reminder",
                        actionSummary = "Deleted reminder “${match.title}”",
                        riskTier = "T1",
                        policyDecision = "AUTO_ALLOW",
                        outcomeStatus = "Completed",
                        undoPayloadJson = JsonCodec.encode(
                            mapOf(
                                "undoKind" to "reminder_delete",
                                "title" to match.title,
                                "triggerAtMs" to match.triggerAtMs,
                                "timeZone" to match.timeZone
                            )
                        )
                    )
                    Reply("Deleted reminder “${match.title}”.")
                }
            }
            else -> {
                val title = command.text?.trim().orEmpty()
                if (title.isBlank()) return Reply("Specify what you want to be reminded about.", false)
                val zone = ZoneId.systemDefault()
                val triggerAt = ReminderScheduler.parseTimeSpec(command.timeSpec, System.currentTimeMillis(), zone)
                val entity = ReminderEntity(title = title, triggerAtMs = triggerAt, timeZone = zone.id)
                val id = dao.insertReminder(entity)
                app.autonomy.recordAudit(
                    toolId = "tasks.reminder",
                    actionSummary = "Created reminder “$title”",
                    riskTier = "T1",
                    policyDecision = "AUTO_ALLOW",
                    outcomeStatus = "Completed",
                    undoPayloadJson = JsonCodec.encode(mapOf("undoKind" to "reminder_create", "reminderId" to id))
                )
                app.memoryEngine.trackCommitment(title = title, dueAtMs = triggerAt, sourceRef = "reminder:$id")
                if (triggerAt > 0L) {
                    ReminderScheduler.schedule(app, entity.copy(id = id))
                    Reply("Reminder saved for ${ReminderScheduler.formatTrigger(triggerAt, zone)}: $title.", ExecutionOutcome.SCHEDULED)
                } else {
                    Reply("Saved unscheduled reminder: $title.")
                }
            }
        }
    }

    suspend fun handleNote(command: AgentCommand.Note): Reply {
        return when (command.action) {
            "list" -> {
                val notes = dao.allNotes()
                if (notes.isEmpty()) Reply("You have no saved notes.")
                else Reply(notes.take(5).mapIndexed { i, n ->
                    val prefix = if (n.title.isNotBlank()) "${n.title}: " else ""
                    "${i + 1}. $prefix${n.content}"
                }.joinToString(". ") + ".")
            }
            "search" -> {
                val q = command.query?.trim().orEmpty()
                val hits = app.memoryEngine.searchNotesSemantic(q, limit = 5)
                if (hits.isEmpty()) Reply("No notes matched “$q”.", false)
                else Reply(hits.take(5).joinToString(". ") { it.content } + ".")
            }
            "append" -> {
                val title = command.title?.trim().orEmpty()
                val extra = command.content?.trim().orEmpty()
                if (title.isBlank() || extra.isBlank()) return Reply("Specify both the note title and text to append.", false)
                val target = dao.allNotes().firstOrNull {
                    it.title.equals(title, true) || it.title.contains(title, true) || it.content.startsWith(title, true)
                } ?: return Reply("No note matched “$title”.", false)
                val updated = "${target.content}\n$extra".take(1000)
                dao.updateNoteContent(target.id, updated)
                app.memoryEngine.remember(type = "NOTE", content = if (target.title.isNotBlank()) "${target.title}: $updated" else updated, importanceScore = 0.85f)
                Reply("Appended to note “${target.title.ifBlank { title }}”.")
            }
            "delete" -> {
                val q = command.query?.trim().orEmpty()
                if (q.isBlank()) return Reply("Specify which note to delete.", false)
                val all = dao.allNotes()
                val matches = all.filter { it.content.contains(q, ignoreCase = true) || it.title.contains(q, ignoreCase = true) }
                val match = matches.singleOrNull()
                    ?: return Reply(if (matches.isEmpty()) "No note matched “$q”." else "Multiple notes matched “$q”. Be more specific.", false)
                dao.deleteNote(match.id)
                app.memoryEngine.removeNoteMemory(match.content)
                app.autonomy.recordAudit(
                    toolId = "tasks.note",
                    actionSummary = "Deleted note",
                    riskTier = "T1",
                    policyDecision = "AUTO_ALLOW",
                    outcomeStatus = "Completed",
                    undoPayloadJson = JsonCodec.encode(mapOf("undoKind" to "note_delete", "content" to match.content))
                )
                Reply("Deleted note: ${match.title.ifBlank { match.content.take(60) }}.")
            }
            else -> {
                val title = command.title?.trim().orEmpty()
                val body = command.content?.trim().orEmpty()
                if (body.isBlank()) return Reply("Say what to save in the note.", false)
                val clipped = body.take(500)
                val noteId = dao.insertNote(NoteEntity(content = clipped, title = title.take(100)))
                val memText = if (title.isNotBlank()) "$title: $clipped" else clipped
                app.memoryEngine.remember(type = "NOTE", content = memText, importanceScore = 0.8f)
                app.autonomy.recordAudit(
                    toolId = "tasks.note",
                    actionSummary = "Saved note",
                    riskTier = "T1",
                    policyDecision = "AUTO_ALLOW",
                    outcomeStatus = "Completed",
                    undoPayloadJson = JsonCodec.encode(mapOf("undoKind" to "note_create", "noteId" to noteId, "content" to clipped))
                )
                Reply(if (title.isNotBlank()) "Created note “$title”." else "Saved note.")
            }
        }
    }

    suspend fun handleRoutine(context: Context, command: AgentCommand.Routine, thread: String): Reply {
        return when (command.action) {
            "list" -> {
                val routines = dao.allRoutines()
                if (routines.isEmpty()) Reply("No saved routines yet.")
                else Reply("Routines: " + routines.joinToString(", ") { it.name } + ".")
            }
            "delete" -> {
                val name = command.name?.trim().orEmpty()
                val target = dao.allRoutines().firstOrNull { it.name.equals(name, ignoreCase = true) }
                    ?: return Reply("No routine named “$name”.", false)
                dao.deleteRoutine(target.id)
                Reply("Deleted routine ${target.name}.")
            }
            "create" -> {
                val name = command.name?.trim().orEmpty()
                val rawSteps = command.stepsRaw?.trim().orEmpty()
                if (name.isBlank() || rawSteps.isBlank()) return Reply("Provide a routine name and steps.", false)
                val pieces = splitRoutineSteps(rawSteps)
                if (pieces.isEmpty() || pieces.size > 5) return Reply("A routine needs 1 to 5 supported steps.", false)
                val parsed = pieces.map(AgentParser::parse)
                if (parsed.any { it is AgentCommand.Unknown || it is AgentCommand.Routine }) {
                    return Reply("One or more routine steps are unsupported.", false)
                }
                dao.insertRoutine(RoutineEntity(name = name, stepsRaw = pieces.joinToString("\n")))
                Reply("Saved routine “$name” with ${pieces.size} steps.")
            }
            "run" -> {
                val name = command.name?.trim().orEmpty()
                val routine = dao.allRoutines().firstOrNull { it.name.equals(name, ignoreCase = true) }
                    ?: return Reply("No routine named “$name”.", false)
                val steps = routine.stepsRaw.lines().map(String::trim).filter(String::isNotBlank)
                if (steps.isEmpty()) return Reply("Routine “${routine.name}” has no steps.", false)
                val parsed = steps.map {
                    AgentParser.parseMatched(it, app.preferences.fuzzyEnabled, app.preferences.matchThreshold.toDouble(), app.preferences.matchMargin.toDouble())
                }
                if (parsed.any { it is AgentCommand.Unknown || it is AgentCommand.Routine }) {
                    return Reply("Routine “${routine.name}” contains an unsupported step.", false)
                }
                app.orchestrator.executeRoutineSteps(context, parsed, thread)
            }
            else -> Reply("Unsupported routine action.", false)
        }
    }

    private fun splitRoutineSteps(raw: String): List<String> = raw
        .split(Regex("\\s*(?:;|,\\s*(?:and then|then|and)?|\\s+(?:and then|then)\\s+|\\s+and\\s+)\\s*", RegexOption.IGNORE_CASE))
        .map(String::trim)
        .filter(String::isNotBlank)
}
