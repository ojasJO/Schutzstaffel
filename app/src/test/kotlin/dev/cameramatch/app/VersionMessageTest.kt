package dev.cameramatch.app

import dev.cameramatch.protocol.ProtocolVersion
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionMessageTest {
    @Test fun theMessageNamesThePhoneToUpdate() {
        assertTrue(versionMessage(ProtocolVersion.MAJOR - 1).startsWith("The host has an older version"))
        assertTrue(versionMessage(ProtocolVersion.MAJOR + 1).startsWith("This phone has an older version"))
    }
}
