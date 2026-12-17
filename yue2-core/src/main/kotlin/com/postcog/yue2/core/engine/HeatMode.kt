package com.postcog.yue2.core.engine

/** What a long job does when the phone reports that it is getting hot ([HeatGovernor]). */
public enum class HeatMode(public val wire: String, public val label: String) {
    EASE("ease", "Slow down when hot, pause when very hot"),
    COOL("cool", "Stay cooler: rest early and longer"),
    FULL("full", "Keep going at full speed");

    public companion object {
        public fun fromWire(wire: String?): HeatMode = entries.firstOrNull { it.wire == wire } ?: EASE
    }
}

/**
 * Turns Android's thermal status (0 none, 1 light, 2 moderate, 3 severe, 4 and up critical) into rests between
 * the engine's steps. One per job: a pause lasts until the phone has cooled below the level that caused it.
 */
public class HeatGovernor(private val mode: HeatMode) {
    private var paused = false

    /** Rest after each step in percent of the step's own time, 0 for none, or [PAUSE]. */
    public fun restPercent(status: Int): Int {
        if (mode == HeatMode.FULL) return 0
        val resumeAt = if (mode == HeatMode.COOL) LIGHT else MODERATE
        paused = status >= SEVERE || paused && status > resumeAt
        return when {
            paused -> PAUSE
            status >= MODERATE -> if (mode == HeatMode.COOL) 100 else 33
            status == LIGHT -> if (mode == HeatMode.COOL) 33 else 0
            else -> 0
        }
    }

    public companion object {
        public const val PAUSE: Int = -1
        private const val LIGHT = 1
        private const val MODERATE = 2
        private const val SEVERE = 3
    }
}
