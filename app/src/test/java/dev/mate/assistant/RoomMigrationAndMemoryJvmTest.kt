package dev.mate.assistant

import androidx.sqlite.db.SupportSQLiteDatabase
import dev.mate.tools.JsonCodec
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager

class RoomMigrationAndMemoryJvmTest {

    @Test
    fun migrationsFromV1PreserveDataAndQuarantineLegacyInterruptedActions() {
        val schemaFile = listOf(
            File("schemas/dev.mate.assistant.MateTasksStore/1.json"),
            File("app/schemas/dev.mate.assistant.MateTasksStore/1.json")
        ).first { it.exists() }
        val root = JsonCodec.parseObject(schemaFile.readText()).getOrThrow()
        @Suppress("UNCHECKED_CAST")
        val dbObj = root["database"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val entities = dbObj["entities"] as List<Map<String, Any?>>

        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { stmt ->
                for (entity in entities) {
                    val table = entity["tableName"] as String
                    val createSql = (entity["createSql"] as String).replace("\${TABLE_NAME}", table)
                    stmt.execute(createSql)
                    @Suppress("UNCHECKED_CAST")
                    val indices = entity["indices"] as? List<Map<String, Any?>> ?: emptyList()
                    for (idx in indices) {
                        val idxSql = (idx["createSql"] as String).replace("\${TABLE_NAME}", table)
                        stmt.execute(idxSql)
                    }
                }

                // Seed v0.9.6 data into every v1 table
                stmt.execute("INSERT INTO reminders (title, triggerAtMs, timeZone, completed, createdAt) VALUES ('Check oven', 9000, 'UTC', 0, 100)")
                stmt.execute("INSERT INTO notes (content, createdAt) VALUES ('Gate code is 4412', 100)")
                stmt.execute("INSERT INTO routines (name, stepsRaw, createdAt) VALUES ('morning', 'check battery', 100)")
                stmt.execute("INSERT INTO scheduled_chains (title, stepsRaw, triggerAtMs, timeZone, status, lastOutput, createdAt) VALUES ('Morning ping', '[]', 9000, 'UTC', 'Scheduled', '', 100)")
                stmt.execute("INSERT INTO banned_people (kind, displayName, identifier, normalizedKey, muteMessages, autoAnswer, createdAt) VALUES ('PHONE', 'Spam', '03001234567', '3001234567', 1, 1, 100)")
                stmt.execute("INSERT INTO banned_call_records (source, personLabel, identifier, actionTaken, durationSec, createdAt) VALUES ('Phone', 'Spam', '03001234567', 'Rejected', 0, 100)")
                stmt.execute("INSERT INTO auton_lessons (kind, patternKey, contextPkg, resolution, failureReason, failCount, successCount, updatedAt) VALUES ('PHRASE_FIX', 'check juice', '', 'check battery', '', 0, 2, 100)")
            }

            // Upgrade an existing database through the pre-ledger schema.
            val proxy = jdbcProxy(conn)
            MateTasksStore.MIGRATION_1_2.migrate(proxy)
            MateTasksStore.MIGRATION_2_3.migrate(proxy)
            MateTasksStore.MIGRATION_3_4.migrate(proxy)
            MateTasksStore.MIGRATION_4_5.migrate(proxy)

            // Assert zero data loss on all v1 tables
            conn.createStatement().use { stmt ->
                stmt.executeQuery("SELECT title FROM reminders").use { rs ->
                    assertTrue(rs.next()); assertEquals("Check oven", rs.getString(1))
                }
                stmt.executeQuery("SELECT content FROM notes").use { rs ->
                    assertTrue(rs.next()); assertEquals("Gate code is 4412", rs.getString(1))
                }
                stmt.executeQuery("SELECT name FROM routines").use { rs ->
                    assertTrue(rs.next()); assertEquals("morning", rs.getString(1))
                }
                stmt.executeQuery("SELECT title FROM scheduled_chains").use { rs ->
                    assertTrue(rs.next()); assertEquals("Morning ping", rs.getString(1))
                }
                stmt.executeQuery("SELECT normalizedKey FROM banned_people").use { rs ->
                    assertTrue(rs.next()); assertEquals("3001234567", rs.getString(1))
                }
                stmt.executeQuery("SELECT actionTaken FROM banned_call_records").use { rs ->
                    assertTrue(rs.next()); assertEquals("Rejected", rs.getString(1))
                }
                stmt.executeQuery("SELECT patternKey FROM auton_lessons").use { rs ->
                    assertTrue(rs.next()); assertEquals("check juice", rs.getString(1))
                }

                // Verify v2, v3, and v4 tables accept inserts and queries
                stmt.execute(
                    "INSERT INTO memory_chunks (uuid, type, content, embedding, importanceScore, createdAt, updatedAt, lastAccessedAt, accessCount, originDeviceId, privacyRedacted) " +
                        "VALUES ('u-1', 'NOTE', 'Gate code 4412', X'0000803F', 0.9, 100, 100, 100, 1, 'android-test', 0)"
                )
                stmt.execute(
                    "INSERT INTO entity_nodes (uuid, kind, name, canonicalKey, metadataJson, updatedAt, originDeviceId) " +
                        "VALUES ('e-1', 'CONTACT', 'Ali', 'ali', '{}', 100, 'android-test')"
                )
                stmt.execute(
                    "INSERT INTO commitments (uuid, title, counterpartyEntityId, dueAt, status, sourceRef, confidence, createdAt, updatedAt, originDeviceId) " +
                        "VALUES ('c-1', 'Send slides', 1, 5000, 'OPEN', 'chat:1', 0.9, 100, 100, 'android-test')"
                )
                stmt.execute(
                    "INSERT INTO task_graphs (graphId, title, status, summary, scheduledChainId, createdAt, updatedAt, originDeviceId) " +
                        "VALUES ('g-1', 'Morning DAG', 'PENDING', '', NULL, 100, 100, 'android-test')"
                )
                stmt.execute(
                    "INSERT INTO task_nodes (graphId, nodeId, nodeType, title, dependsOnJson, toolOrSubagentId, inputTemplateJson, conditionExpr, trueBranchJson, falseBranchJson, status, retryCount, maxRetries, retryDelayMs, requiresForegroundUi, outputPayloadJson, errorDetail, updatedAt) " +
                        "VALUES ('g-1', 'n1', 'TOOL_CALL', 'Time', '[]', 'facts.device_info', '{}', '', '[]', '[]', 'PENDING', 0, 0, 250, 0, '', '', 100)"
                )
                stmt.execute(
                    "INSERT INTO trust_rules (uuid, toolId, scopePattern, maxRiskTier, enabled, expiresAtMs, createdAt, updatedAt, originDeviceId) " +
                        "VALUES ('tr-1', 'comms.whatsapp', 'recipient:Mama G', 'T2', 1, 0, 100, 100, 'android-test')"
                )
                stmt.execute(
                    "INSERT INTO approval_requests (uuid, graphId, nodeId, toolId, riskTier, title, summary, paramsJson, scopeSuggestion, status, createdAt, expiresAtMs, resolvedAt, originDeviceId) " +
                        "VALUES ('ap-1', 'g-1', 'n1', 'comms.whatsapp', 'T2', 'Send message', 'Msg Mama', '{}', '*', 'PENDING', 100, 900100, 0, 'android-test')"
                )
                stmt.execute(
                    "INSERT INTO audit_events (uuid, toolId, actionSummary, riskTier, policyDecision, outcomeStatus, undoPayloadJson, undone, createdAt, updatedAt, originDeviceId) " +
                        "VALUES ('au-1', 'tasks.note', 'Saved note', 'T1', 'AUTO_ALLOW', 'Completed', '{}', 0, 100, 100, 'android-test')"
                )
                stmt.execute(
                    "INSERT INTO missions (uuid, title, goalPrompt, triggerSpecJson, conditionRule, actionGraphTemplate, autonomyTierCap, cooldownMinutes, quietHoursPolicy, status, lastTriggeredAtMs, createdAt, updatedAt, originDeviceId) " +
                        "VALUES ('m-1', 'Low battery', 'Alert <= 15%', '{\"triggerType\":\"BATTERY_THRESHOLD\"}', 'battery <= 15', '{}', 'T1', 60, 'BATCH_FOR_BRIEFING', 'ACTIVE', 0, 100, 100, 'android-test')"
                )
                stmt.execute(
                    "INSERT INTO pulse_briefings (uuid, kind, title, body, itemCount, dismissed, createdAt) " +
                        "VALUES ('b-1', 'MORNING_BRIEF', 'Morning Brief', 'All clear', 0, 0, 100)"
                )
                stmt.executeQuery("SELECT COUNT(*) FROM memory_chunks").use { rs -> assertTrue(rs.next()); assertEquals(1, rs.getInt(1)) }
                stmt.executeQuery("SELECT COUNT(*) FROM entity_nodes").use { rs -> assertTrue(rs.next()); assertEquals(1, rs.getInt(1)) }
                stmt.executeQuery("SELECT COUNT(*) FROM commitments").use { rs -> assertTrue(rs.next()); assertEquals(1, rs.getInt(1)) }
                stmt.executeQuery("SELECT COUNT(*) FROM task_graphs").use { rs -> assertTrue(rs.next()); assertEquals(1, rs.getInt(1)) }
                stmt.executeQuery("SELECT COUNT(*) FROM task_nodes").use { rs -> assertTrue(rs.next()); assertEquals(1, rs.getInt(1)) }
                stmt.executeQuery("SELECT COUNT(*) FROM trust_rules").use { rs -> assertTrue(rs.next()); assertEquals(1, rs.getInt(1)) }
                stmt.executeQuery("SELECT COUNT(*) FROM approval_requests").use { rs -> assertTrue(rs.next()); assertEquals(1, rs.getInt(1)) }
                stmt.executeQuery("SELECT COUNT(*) FROM audit_events").use { rs -> assertTrue(rs.next()); assertEquals(1, rs.getInt(1)) }
                stmt.executeQuery("SELECT COUNT(*) FROM missions").use { rs -> assertTrue(rs.next()); assertEquals(1, rs.getInt(1)) }
                stmt.executeQuery("SELECT COUNT(*) FROM pulse_briefings").use { rs -> assertTrue(rs.next()); assertEquals(1, rs.getInt(1)) }
                stmt.executeUpdate("UPDATE task_nodes SET status = 'RUNNING' WHERE graphId = 'g-1'")
                stmt.executeUpdate("UPDATE scheduled_chains SET status = 'Running'")
            }

            MateTasksStore.MIGRATION_5_6.migrate(proxy)
            conn.createStatement().use { stmt ->
                stmt.executeQuery("SELECT status, title FROM task_nodes WHERE graphId = 'g-1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("OUTCOME_UNKNOWN", rs.getString("status"))
                    assertEquals("Time", rs.getString("title"))
                }
                stmt.executeQuery("SELECT status, title FROM scheduled_chains").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("Outcome unknown", rs.getString("status"))
                    assertEquals("Morning ping", rs.getString("title"))
                }
                stmt.executeQuery("SELECT content FROM notes").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("Gate code is 4412", rs.getString("content"))
                }
                val insert = "INSERT OR IGNORE INTO external_dispatches (attemptId, executionId, nodeId, requestId, channel, outcome, updatedAt) "
                assertEquals(1, stmt.executeUpdate(insert + "VALUES ('a-1', 'g-1', 'n1', 'r-1', 'message', 'RUNNING', 100)"))
                assertEquals(0, stmt.executeUpdate(insert + "VALUES ('a-2', 'g-1', 'n1', 'r-2', 'reply', 'RUNNING', 101)"))
                assertEquals(1, stmt.executeUpdate(insert + "VALUES ('a-3', 'g-1', 'n2', 'r-1', 'message', 'RUNNING', 102)"))
                stmt.executeUpdate(
                    """INSERT INTO scheduled_chains (title,stepsRaw,triggerAtMs,timeZone,status,lastOutput,createdAt)
                        VALUES ('Legacy send','mate-steps-v1:[{"kind":"Message"}]',1000,'UTC','Scheduled','',100)"""
                )
            }
            MateTasksStore.MIGRATION_6_7.migrate(proxy)
            conn.createStatement().use { stmt ->
                stmt.executeQuery("SELECT executionMode, expiresAtMs FROM scheduled_chains WHERE title = 'Legacy send'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("RUN_QUIETLY", rs.getString("executionMode"))
                    assertEquals(901000L, rs.getLong("expiresAtMs"))
                }
                stmt.executeQuery("SELECT executionMode, expiresAtMs FROM scheduled_chains WHERE title = 'Morning ping'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("RUN_QUIETLY", rs.getString("executionMode"))
                    assertEquals(0L, rs.getLong("expiresAtMs"))
                }
            }
        }
    }

    private fun jdbcProxy(conn: Connection): SupportSQLiteDatabase = Proxy.newProxyInstance(
        SupportSQLiteDatabase::class.java.classLoader,
        arrayOf(SupportSQLiteDatabase::class.java)
    ) { _, method, args ->
        when (method.name) {
            "execSQL" -> {
                val sql = args[0] as String
                if (args.size == 1) {
                    conn.createStatement().use { it.execute(sql) }
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val bindArgs = args[1] as Array<out Any?>
                    conn.prepareStatement(sql).use { ps ->
                        bindArgs.forEachIndexed { idx, v -> ps.setObject(idx + 1, v) }
                        ps.execute()
                    }
                }
                null
            }
            "isOpen" -> !conn.isClosed
            "close" -> { conn.close(); null }
            else -> throw UnsupportedOperationException("Unsupported SupportSQLiteDatabase method: ${method.name}")
        }
    } as SupportSQLiteDatabase
}
