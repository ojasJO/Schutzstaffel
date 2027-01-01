package dev.cameramatch.protocol

object ProtocolVersion {
    /**
     * Raise this when old and new phones could not play a fair match together, also when only a rule changed.
     * Version 1 is v0.0.1 and v0.0.2. Version 2 added grenades.
     */
    const val MAJOR = 2
    const val MINOR = 0

    /** Minor changes are additive. Callers must still handle an unknown envelope body. */
    fun accepts(major: Int): Boolean = major == MAJOR
}
