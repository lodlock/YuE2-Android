package com.postcog.yue2.core.engine

/** What the engine does when its checks find that a song leaves its score ([EndingPlan]). */
public enum class FaultMode(public val wire: String, public val label: String) {
    /** The song is finished as it is and the faults are reported; a [SongFix] can follow. */
    ASK("ask", "Tell me, and let me choose"),
    /** The part is drawn again while the song is being made; the first version is not kept. */
    AUTO("auto", "Fix it while making the song");

    public companion object {
        public fun fromWire(wire: String?): FaultMode = entries.firstOrNull { it.wire == wire } ?: ASK
    }
}

/** A new version of a finished song. It keeps the song's music up to the first fault, or up to its outro. */
public data class SongFix(
    /** The finished song's music tokens, comma-separated, as its replay request holds them. */
    val tokens: String,
    /** Only draw a new outro, whatever the checks say. */
    val newEnding: Boolean,
    /** Another number gives another version. */
    val variant: Int,
)

/** Something the checks found, at [seconds] into the song. */
public data class SongFault(val kind: String, val seconds: Double) {
    public fun describe(): String = when (kind) {
        "outro" -> "Sings in the instrumental outro"
        "rest" -> "An instrumental part runs on too long"
        "section" -> "Skips or repeats a section"
        "unsung" -> "Plays a sung section without its vocal"
        "interlude" -> "Sings through an interlude"
        else -> "Leaves its score"
    } + " (noticed at %d:%02d)".format(seconds.toInt() / 60, seconds.toInt() % 60)
}
