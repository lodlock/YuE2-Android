package io.github.lodlock.yue2.core

/** A short original song in YuE2's formats, for trying the tools without your own files. */
public object Samples {
    public const val STYLE: String =
        "English, warm acoustic folk pop, gentle male vocal, acoustic guitar, soft piano, light percussion, 88 BPM"

    public const val LYRICS: String = "[Verse]\n" +
        "Ember glow on the window pane\n" +
        "Hold the warmth against the rain\n" +
        "\n" +
        "[Chorus]\n" +
        "Sing it home, sing it slow\n" +
        "Keep the fire burning low"

    /** Native two-voice ABC: melody with chords in Vocal, the instrument voice resting. */
    public const val ABC: String = "X:1\n" +
        "T:\n" +
        "M:4/4\n" +
        "L:1/32\n" +
        "Q:1/4=88\n" +
        "V: Vocal clef=treble name=\"Vocal Melody\" snm=\"Vocal\"\n" +
        "V: Ins clef=treble name=\"Ins Melody\" snm=\"Inst.\"\n" +
        "K:G\n" +
        "% verse\n" +
        "V: Vocal\n" +
        "\"G\"B8B8A8G8|\"Em\"E16G16|\"C\"c8B8A8G8|\"D\"A24z8|\n" +
        "V: Ins\n" +
        "Z4|\n" +
        "% chorus\n" +
        "V: Vocal\n" +
        "\"G\"d16B8d8|\"C\"e16d16|\"Am7\"c8B8A8B8|\"D7\"A8-\"G\"A8G16|\n" +
        "V: Ins\n" +
        "Z4|\n"
}
