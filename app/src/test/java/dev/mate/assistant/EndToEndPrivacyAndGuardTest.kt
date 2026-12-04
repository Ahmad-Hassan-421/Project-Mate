package dev.mate.assistant

import dev.mate.commands.AgentCommand
import dev.mate.commands.AgentParser
import dev.mate.commands.CommunicationPolicy
import org.junit.Assert.*
import org.junit.Test

class EndToEndPrivacyAndGuardTest {

    @Test
    fun v3SyncReadyFieldsExistOnAllRequiredRoomEntities() {
        val targets = listOf(
            MemoryChunkEntity::class.java,
            CommitmentEntity::class.java,
            MissionEntity::class.java,
            AuditEventEntity::class.java
        )
        for (cls in targets) {
            val names = cls.declaredFields.map { it.name }.toSet()
            assertTrue("${cls.simpleName} missing uuid", "uuid" in names)
            assertTrue("${cls.simpleName} missing updatedAt", "updatedAt" in names)
            assertTrue("${cls.simpleName} missing originDeviceId", "originDeviceId" in names)
        }
    }

    @Test
    fun bannedGuardParsingAndKeyNormalizationHaveZeroRegression() {
        val banPhone = AgentParser.parse("Ban phone +92 300 1234567") as AgentCommand.Ban
        assertEquals("add", banPhone.action)
        assertEquals("phone", banPhone.kind)
        assertEquals("3001234567", CommunicationPolicy.normalizePhoneKey(banPhone.target))

        val banWa = AgentParser.parse("Ban whatsapp Spam User") as AgentCommand.Ban
        assertEquals("add", banWa.action)
        assertEquals("whatsapp", banWa.kind)
        assertEquals("spam user", CommunicationPolicy.normalizeWhatsAppKey(banWa.target))

        val records = AgentParser.parse("Show banned calls") as AgentCommand.Ban
        assertEquals("records", records.action)
    }
}
