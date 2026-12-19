package dev.cameramatch.protocol

import com.google.protobuf.InvalidProtocolBufferException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WireCompatibilityTest {
    @Test
    fun readsAndWritesGoldenShot() {
        val fixture = fixture("client-shot-v1")
        val result = ClientEnvelope.parseFrom(fixture)
        assertEquals(ProtocolVersion.MAJOR, result.major)
        assertEquals(0, result.minor)
        assertEquals(ClientEnvelope.BodyCase.SHOT, result.bodyCase)
        assertEquals("m1", result.shot.matchId)
        assertEquals(5L, result.shot.sequence)
        assertEquals(2L, result.shot.shooterLifeId)
        assertEquals(1200L, result.shot.localShotTimeMs)
        assertTrue(result.shot.hasTargetSlot())
        assertEquals(1, result.shot.targetSlot)
        assertTrue(result.shot.hasTargetLifeId())
        assertEquals(3L, result.shot.targetLifeId)

        val shot = Shot.newBuilder()
            .setMatchId("m1")
            .setSequence(5)
            .setShooterLifeId(2)
            .setLocalShotTimeMs(1200)
            .setTargetSlot(1)
            .setTargetLifeId(3)
        assertArrayEquals(fixture, ClientEnvelope.newBuilder().setMajor(1).setShot(shot).build().toByteArray())
    }

    @Test
    fun readsAndWritesGoldenCommandResult() {
        val fixture = fixture("server-command-result-v1")
        val decoded = ServerEnvelope.parseFrom(fixture)
        assertEquals(ServerEnvelope.BodyCase.COMMAND_RESULT, decoded.bodyCase)
        assertEquals(5L, decoded.commandResult.sequence)
        assertTrue(decoded.commandResult.accepted)
        assertEquals(20, decoded.commandResult.ammo)
        assertEquals(1000L, decoded.commandResult.nextFireAtMs)
        assertEquals(9L, decoded.commandResult.revision)

        val result = CommandResult.newBuilder()
            .setSequence(5)
            .setAccepted(true)
            .setAmmo(20)
            .setNextFireAtMs(1000)
            .setRevision(9)
        assertArrayEquals(
            fixture,
            ServerEnvelope.newBuilder().setMajor(1).setCommandResult(result).build().toByteArray(),
        )
    }

    @Test
    fun missesKeepTargetPresenceUnset() {
        val shot = Shot.newBuilder().setMatchId("m1").setSequence(1).setShooterLifeId(1)
        val miss = Shot.parseFrom(shot.build().toByteArray())
        assertFalse(miss.hasTargetSlot())
        assertFalse(miss.hasTargetLifeId())
        val withTarget = Shot.parseFrom(shot.setTargetSlot(0).setTargetLifeId(0).build().toByteArray())
        assertTrue(withTarget.hasTargetSlot())
        assertTrue(withTarget.hasTargetLifeId())
    }

    @Test
    fun welcomeWithNoGroupCapabilitiesKeepsTheDuelDefault() {
        val original = Welcome.newBuilder().setRoomId("r1").setSlot(1).build()
        assertEquals(0, Welcome.parseFrom(original.toByteArray()).qualifiedGroupsCount)
        val qualified = original.toBuilder().addQualifiedGroups(
            GroupCapability.newBuilder().setMode(MatchMode.MATCH_MODE_TEAMS).setPlayerCount(6),
        ).build()
        val restored = Welcome.parseFrom(qualified.toByteArray())
        assertEquals(MatchMode.MATCH_MODE_TEAMS, restored.getQualifiedGroups(0).mode)
        assertEquals(6, restored.getQualifiedGroups(0).playerCount)
    }

    @Test
    fun groupUnqualifiedRejectionAndCalibrationSlotOnlyFieldsRoundTrip() {
        assertEquals(23, RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED.number)
        assertEquals(1, ProtocolVersion.MINOR)
        val result = ServerEnvelope.parseFrom(
            ServerEnvelope.newBuilder()
                .setMajor(ProtocolVersion.MAJOR)
                .setMinor(ProtocolVersion.MINOR)
                .setCommandResult(
                    CommandResult.newBuilder()
                        .setSequence(4)
                        .setAccepted(false)
                        .setReason(RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED),
                )
                .build()
                .toByteArray(),
        )
        assertEquals(RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED, result.commandResult.reason)
        assertFalse(result.commandResult.accepted)

        val calibration = ClientEnvelope.parseFrom(
            ClientEnvelope.newBuilder()
                .setMajor(ProtocolVersion.MAJOR)
                .setMinor(ProtocolVersion.MINOR)
                .setControlMatchId("1")
                .setControlSequence(2)
                .setCalibrationStatus(
                    CalibrationStatus.newBuilder()
                        .setRosterRevision(3)
                        .setStage(1)
                        .setResult(CalibrationResult.CALIBRATION_RESULT_CONFLICT)
                        .addConflictingSlots(2)
                        .addConflictingSlots(4),
                )
                .build()
                .toByteArray(),
        )
        assertEquals(listOf(2, 4), calibration.calibrationStatus.conflictingSlotsList)
        assertEquals(CalibrationResult.CALIBRATION_RESULT_CONFLICT, calibration.calibrationStatus.result)
    }

    @Test
    fun preservesUnknownFieldsAndRejectsTruncation() {
        val fixture = fixture("client-shot-v1")
        val withFutureField = fixture + byteArrayOf(0xf8.toByte(), 0x03, 0x01)
        assertArrayEquals(withFutureField, ClientEnvelope.parseFrom(withFutureField).toByteArray())
        assertThrows(InvalidProtocolBufferException::class.java) {
            ClientEnvelope.parseFrom(fixture.copyOf(fixture.size - 1))
        }
        assertFalse(ProtocolVersion.accepts(0))
        assertFalse(ProtocolVersion.accepts(2))
    }

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResource("/wire/$name.hex")).readText()
            .trim()
            .split(Regex("\\s+"))
            .map { it.toInt(16).toByte() }
            .toByteArray()
}
