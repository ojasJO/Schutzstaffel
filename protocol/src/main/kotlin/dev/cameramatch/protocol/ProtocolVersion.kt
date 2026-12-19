package dev.cameramatch.protocol

object ProtocolVersion {
    const val MAJOR = 1
    const val MINOR = 1

    /** Minor changes are additive. Callers must still handle an unknown envelope body. */
    fun accepts(major: Int): Boolean = major == MAJOR
}
