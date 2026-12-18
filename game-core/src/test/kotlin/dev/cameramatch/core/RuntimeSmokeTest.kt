package dev.cameramatch.core

import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimeSmokeTest {
    @Test
    fun executesKotlinOnPlainJvm() {
        assertEquals(listOf(1, 2, 3), sequenceOf(3, 1, 2).sorted().toList())
    }
}
