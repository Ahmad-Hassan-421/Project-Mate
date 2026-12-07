package dev.mate.tools

import dev.mate.commands.ExecutionOutcome
import dev.mate.commands.MessageEvidence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout

data class DeviceStateSnapshot(
    val activePackage: String = "",
    val batteryPercent: Int? = null,
    val isCharging: Boolean? = null,
    val localTimeText: String = "",
    val isLocked: Boolean = false,
    val privacyMode: Boolean = false,
    val memorySnippets: List<String> = emptyList(),
    val activeCommitments: List<String> = emptyList(),
    val availableTools: List<ToolDescriptor> = emptyList()
) {
    fun toCompactPromptBlock(): String = buildString {
        appendLine("DEVICE_STATE:")
        appendLine("active_package=$activePackage, locked=$isLocked, privacy_mode=$privacyMode")
        if (batteryPercent != null) appendLine("battery=$batteryPercent% charging=${isCharging ?: "unknown"}")
        if (localTimeText.isNotBlank()) appendLine("time=$localTimeText")
        if (!privacyMode && memorySnippets.isNotEmpty()) {
            appendLine("MEMORY:")
            memorySnippets.take(4).forEach { appendLine("- $it") }
        }
        if (!privacyMode && activeCommitments.isNotEmpty()) {
            appendLine("COMMITMENTS:")
            activeCommitments.take(3).forEach { appendLine("- $it") }
        }
        appendLine("AVAILABLE_TOOLS:")
        availableTools.forEach { t ->
            appendLine("- ${t.id} [${t.executionLayer.name}, ${t.riskTier.name}]: ${t.description} params=${t.parameterSchema.compactDescription()}")
        }
    }
}

data class ReActTraceStep(
    val stepIndex: Int,
    val thought: String,
    val toolId: String? = null,
    val params: Map<String, Any?> = emptyMap(),
    val observation: String? = null,
    val isFinal: Boolean = false
)

data class ReActOutcome(
    val finalResponse: String,
    val outcome: ExecutionOutcome,
    val steps: List<ReActTraceStep>,
    val usedModel: String,
    val messageEvidence: MessageEvidence? = null
) {
    val success get() = outcome.verified
    val awaitingInput get() = outcome.awaitingInput
    val needsUnlock get() = outcome == ExecutionOutcome.PAUSED_UNLOCK
}

/**
 * Deliberative Tier-2 ReAct loop (Thought -> ToolCall -> Observation -> FinalResponse).
 * Enforces maxSteps=8, duplicate-call detection, malformed-JSON self-repair (max 2 retries),
 * and strict per-step timeout with deterministic fallback.
 */
class AutonReActEngine(
    private val registry: ToolRegistry,
    private val llmEngine: LocalLlmEngine,
    private val fallbackProvider: LlmInferenceProvider = HeuristicFallbackProvider(),
    private val maxSteps: Int = 8,
    private val maxJsonRetries: Int = 2,
    private val stepTimeoutMs: Long = 15_000L
) {
    suspend fun run(
        userQuery: String,
        snapshot: DeviceStateSnapshot,
        ctx: ToolExecutionContext,
        stateFlow: MutableStateFlow<AutonExecutionState>
    ): ReActOutcome {
        val trace = mutableListOf<ReActTraceStep>()
        val seenCalls = HashSet<String>()
        var usedModel = "No local inference"

        val systemPrompt = buildString {
            appendLine("You are Auton 2.0, an offline-first mobile agent.")
            appendLine("Respond ONLY with valid JSON using one of two forms:")
            appendLine("1) {\"thought\":\"...\",\"action\":\"tool_call\",\"tool\":\"<tool_id>\",\"params\":{...}}")
            appendLine("2) {\"thought\":\"...\",\"action\":\"final_response\",\"response\":\"...\"}")
            appendLine("Prefer NATIVE_API / INTENT_OR_PROVIDER tools over ACCESSIBILITY_UI_FALLBACK.")
            appendLine("Describe only results established by tool observations. Ask for missing input without claiming an action ran.")
        }

        val messages = mutableListOf(
            LlmMessage("system", systemPrompt),
            LlmMessage("user", snapshot.toCompactPromptBlock() + "\nUSER_QUERY: $userQuery")
        )

        for (step in 1..maxSteps) {
            stateFlow.value = AutonExecutionState.Thinking(step, "Planning step $step…")

            val parsedDecision = requestStructuredStep(messages, stepTimeoutMs)
            usedModel = parsedDecision.modelName
            val obj = parsedDecision.json

            if (obj == null) {
                val fallbackSummary = trace.lastOrNull { !it.observation.isNullOrBlank() }?.observation
                    ?.removePrefix("SUCCESS:")?.removePrefix("FAILED:")?.trim()
                val msg = fallbackSummary?.ifBlank { null }
                    ?: "I couldn’t structure a valid plan for that request."
                stateFlow.value = AutonExecutionState.Failed(msg)
                return ReActOutcome(
                    finalResponse = msg,
                    outcome = ExecutionOutcome.FAILED,
                    steps = trace,
                    usedModel = usedModel
                )
            }

            val thought = obj["thought"]?.toString()?.ifBlank { null } ?: "Evaluating next step"
            val action = obj["action"]?.toString()?.lowercase().orEmpty()
            messages += LlmMessage("assistant", JsonCodec.encode(obj))

            if (action == "final_response" || (!obj.containsKey("tool") && obj.containsKey("response"))) {
                val responseText = obj["response"]?.toString()?.trim().orEmpty()
                    .ifBlank { "Done." }
                val lastFailure = trace.lastOrNull { it.observation?.startsWith("FAILED:") == true }?.observation
                val outcome = when {
                    trace.isEmpty() -> ExecutionOutcome.NEEDS_CLARIFICATION
                    lastFailure == null -> ExecutionOutcome.SUCCEEDED
                    trace.any { it.observation?.startsWith("SUCCESS:") == true } -> ExecutionOutcome.PARTIALLY_COMPLETED
                    else -> ExecutionOutcome.FAILED
                }
                val verifiedResponse = when {
                    trace.isEmpty() -> "Which supported action would you like me to perform?"
                    lastFailure != null -> "${outcome.label}. ${lastFailure.removePrefix("FAILED:").trim()}"
                    else -> responseText
                }
                trace += ReActTraceStep(stepIndex = step, thought = thought, isFinal = true)
                stateFlow.value = AutonExecutionState.fromTool(outcome, verifiedResponse)
                return ReActOutcome(
                    finalResponse = verifiedResponse,
                    outcome = outcome,
                    steps = trace,
                    usedModel = usedModel
                )
            }

            val toolId = obj["tool"]?.toString()?.trim().orEmpty()
            @Suppress("UNCHECKED_CAST")
            val rawParams = (obj["params"] as? Map<String, Any?>) ?: emptyMap()

            val tool = registry.get(toolId)
            if (tool == null) {
                val obs = "FAILED: Unknown tool '$toolId'. Choose an id from AVAILABLE_TOOLS or emit final_response."
                trace += ReActTraceStep(step, thought, toolId, rawParams, obs)
                messages += LlmMessage("user", "OBSERVATION: $obs")
                continue
            }

            if (tool.riskTier >= RiskTier.T2 && ctx.extras["dagApproved"] != true) {
                val output = "${tool.name} requires an explicit command or approval."
                val outcome = ExecutionOutcome.NEEDS_CLARIFICATION
                trace += ReActTraceStep(step, thought, toolId, observation = output)
                stateFlow.value = AutonExecutionState.fromTool(outcome, output)
                return ReActOutcome(output, outcome, trace, usedModel)
            }

            val validated = tool.parameterSchema.validate(rawParams)
            if (validated.isFailure) {
                val obs = "FAILED: ${validated.exceptionOrNull()?.message ?: "Invalid parameters"}"
                trace += ReActTraceStep(step, thought, toolId, rawParams, obs)
                messages += LlmMessage("user", "OBSERVATION: $obs")
                continue
            }
            val params = validated.getOrThrow()

            val callSignature = "$toolId|${params.canonicalKey()}"
            if (!seenCalls.add(callSignature)) {
                val obs = "FAILED: Duplicate tool call ($toolId) avoided. Try another tool or return final_response."
                trace += ReActTraceStep(step, thought, toolId, rawParams, obs)
                messages += LlmMessage("user", "OBSERVATION: $obs")
                continue
            }

            if (tool.requiresNetwork && !ctx.allowNetwork) {
                val msg = "Network tool '$toolId' is blocked in offline mode."
                val outcome = ExecutionOutcome.WAITING_NETWORK
                val obs = "${outcome.label}: $msg"
                trace += ReActTraceStep(step, thought, toolId, rawParams, obs)
                stateFlow.value = AutonExecutionState.fromTool(outcome, msg)
                return ReActOutcome(msg, outcome, trace, usedModel)
            }

            if (tool.requiresForeground && ctx.isDeviceLocked) {
                val msg = "Unlock your phone before running ${tool.name}."
                trace += ReActTraceStep(step, thought, toolId, rawParams, "FAILED: $msg")
                stateFlow.value = AutonExecutionState.WaitingUnlock(msg)
                return ReActOutcome(
                    finalResponse = msg,
                    outcome = ExecutionOutcome.PAUSED_UNLOCK,
                    steps = trace,
                    usedModel = usedModel
                )
            }

            stateFlow.value = AutonExecutionState.ExecutingTool(tool.name, tool.executionLayer)
            val result = try {
                withTimeout(stepTimeoutMs) { tool.execute(params, ctx.copy(extras = ctx.extras + ("reactStep" to step))) }
            } catch (_: TimeoutCancellationException) {
                val outcome = if (tool.riskTier >= RiskTier.T2) ExecutionOutcome.OUTCOME_UNKNOWN else ExecutionOutcome.FAILED
                ToolResult(outcome, "${tool.name} timed out.", errorCode = "TIMEOUT")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (tool.riskTier >= RiskTier.T2) {
                    ToolResult(ExecutionOutcome.OUTCOME_UNKNOWN, "${tool.name} stopped without reliable outcome evidence.", errorCode = "EXCEPTION")
                } else {
                    ToolResult(success = false, output = e.message ?: "${tool.name} failed.", errorCode = "EXCEPTION")
                }
            }

            val prefix = when (result.outcome) {
                ExecutionOutcome.SUCCEEDED -> "SUCCESS:"
                ExecutionOutcome.FAILED -> "FAILED:"
                else -> "${result.outcome.label}:"
            }
            val observation = "$prefix ${result.output}"
            trace += ReActTraceStep(step, thought, toolId, rawParams, observation)

            if (result.outcome !in setOf(ExecutionOutcome.SUCCEEDED, ExecutionOutcome.FAILED)) {
                stateFlow.value = AutonExecutionState.fromTool(result.outcome, result.output)
                return ReActOutcome(
                    finalResponse = result.output,
                    outcome = result.outcome,
                    steps = trace,
                    usedModel = usedModel,
                    messageEvidence = result.messageEvidence
                )
            }

            messages += LlmMessage("user", "OBSERVATION: $observation\nUSER_QUERY: $userQuery")
        }

        // Max-step stop reached: summarize cleanly.
        val lastSuccess = trace.lastOrNull { it.observation?.startsWith("SUCCESS:") == true }
            ?.observation?.removePrefix("SUCCESS:")?.trim()
        val summary = lastSuccess?.ifBlank { null }
            ?: "Reached the maximum reasoning limit ($maxSteps steps) without completing the request."
        val outcome = if (lastSuccess != null) ExecutionOutcome.PARTIALLY_COMPLETED else ExecutionOutcome.FAILED
        stateFlow.value = AutonExecutionState.fromTool(outcome, summary)
        return ReActOutcome(
            finalResponse = summary,
            outcome = outcome,
            steps = trace,
            usedModel = usedModel
        )
    }

    private data class ParsedDecision(val json: Map<String, Any?>?, val modelName: String)

    private suspend fun requestStructuredStep(
        messages: List<LlmMessage>,
        timeoutMs: Long
    ): ParsedDecision {
        val workingMessages = messages.toMutableList()

        for (attempt in 0..maxJsonRetries) {
            val (raw, model) = try {
                withTimeout(timeoutMs) { llmEngine.generate(LlmCompletionRequest(workingMessages)) }
            } catch (_: Exception) {
                val fb = fallbackProvider.generate(LlmCompletionRequest(messages)).getOrNull().orEmpty()
                return ParsedDecision(JsonCodec.parseObject(fb).getOrNull(), fallbackProvider.displayName)
            }

            val parsed = JsonCodec.parseObject(raw).getOrNull()
            if (parsed != null && isValidDecisionShape(parsed)) {
                return ParsedDecision(parsed, model)
            }
            if (attempt < maxJsonRetries) {
                workingMessages += LlmMessage("assistant", raw.take(300))
                workingMessages += LlmMessage(
                    "user",
                    "REPAIR: Your previous output was not valid ReAct JSON. Reply ONLY with JSON containing 'thought', 'action' ('tool_call' or 'final_response'), and either 'tool'+'params' or 'response'."
                )
            }
        }

        // All retries exhausted on primary LLM -> deterministic fallback provider
        val fb = fallbackProvider.generate(LlmCompletionRequest(messages)).getOrNull().orEmpty()
        return ParsedDecision(JsonCodec.parseObject(fb).getOrNull(), fallbackProvider.displayName)
    }

    private fun isValidDecisionShape(obj: Map<String, Any?>): Boolean {
        val action = obj["action"]?.toString()?.lowercase().orEmpty()
        return when (action) {
            "tool_call" -> !obj["tool"]?.toString().isNullOrBlank()
            "final_response" -> obj.containsKey("response")
            else -> obj.containsKey("response") || !obj["tool"]?.toString().isNullOrBlank()
        }
    }
}
