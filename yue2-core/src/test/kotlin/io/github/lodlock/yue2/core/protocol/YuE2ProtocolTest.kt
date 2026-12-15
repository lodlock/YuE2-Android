package io.github.lodlock.yue2.core.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class YuE2ProtocolTest {
    /** Stand-in tokenizer: one id per character, inside the ordinary vocabulary. */
    private val chars = TextTokenizer { text -> text.map { it.code % 1000 }.toIntArray() }

    @Test fun promptTextMatchesUpstream() {
        val r = SongRequest(style = "pop, 88 BPM", lyrics = "[Verse]\nHello", cot = Cot.FULL)
        assertEquals(
            "Generate a chord-annotated ABC transcription, then generate music with codec tokens from the given conditions.\n" +
                "[Tags]\npop, 88 BPM\n[Lyrics]\n[Verse]\nHello\n",
            r.text(),
        )
    }

    @Test fun suppliedAbcClosesTheScoreAndStartsMusic() {
        val r = SongRequest("s", "l", Cot.FULL, abc = "X:1")
        val p = YuE2Prompt.tokenPrefix(r, chars)
        val abcIds = chars.encode("X:1")
        val tail = intArrayOf(YuE2Tokens.ABC_START) + abcIds + intArrayOf(YuE2Tokens.ABC_END, YuE2Tokens.MUSIC_START)
        assertEquals(YuE2Tokens.EOD, p[0])
        assertContentEquals(tail, p.copyOfRange(p.size - tail.size, p.size))
    }

    @Test fun plannedScoreLeavesAbcOpen() {
        val p = YuE2Prompt.tokenPrefix(SongRequest("s", "l", Cot.MELODY), chars)
        assertEquals(YuE2Tokens.ABC_START, p.last())
    }

    @Test fun offModeSkipsTheScore() {
        val p = YuE2Prompt.tokenPrefix(SongRequest("s", "l", Cot.OFF), chars)
        assertContentEquals(intArrayOf(YuE2Tokens.ABC_START, YuE2Tokens.ABC_END, YuE2Tokens.MUSIC_START), p.copyOfRange(p.size - 3, p.size))
        assertEquals(1.01, SongRequest("s", "l", Cot.OFF).guidance)
        assertEquals(1.0, SongRequest("s", "l", Cot.FULL).guidance)
    }

    @Test fun negativePrefixKeepsAbc() {
        val r = SongRequest("s", "l", Cot.FULL, abc = "X:1")
        val ids = chars.encode("X:1")
        val n = YuE2Prompt.negativePrefix(r, chars, ids)
        assertContentEquals(intArrayOf(YuE2Tokens.EOD) + chars.encode(Cot.FULL.instruction) + intArrayOf(YuE2Tokens.ABC_START) + ids + intArrayOf(YuE2Tokens.ABC_END, YuE2Tokens.MUSIC_START), n)
        assertFailsWith<IllegalArgumentException> { YuE2Prompt.negativePrefix(r, chars, null) }
    }

    @Test fun validationMatchesUpstream() {
        assertFailsWith<IllegalArgumentException> { SongRequest("s", "l", Cot.OFF, abc = "X:1") }
        assertFailsWith<IllegalArgumentException> { SongRequest("s", "l", Cot.FULL, abc = "  ") }
        assertFailsWith<IllegalArgumentException> { SongRequest("s", "l", seed = -1) }
        assertFailsWith<IllegalArgumentException> { SongRequest("s", "l", id = "../x") }
        assertFailsWith<IllegalArgumentException> { SongRequest("s", "l", cfgScale = 21.0) }
        assertFailsWith<IllegalArgumentException> { YuE2Prompt.tokenPrefix(SongRequest("s", "l", abc = "x"), chars, intArrayOf(YuE2Tokens.EOD)) }
        assertFailsWith<IllegalArgumentException> { Sampling(topP = 0.0) }
        assertFailsWith<IllegalArgumentException> { GenerationConfig(odeSteps = 0) }
        assertEquals(Cot.MELODY, Cot.fromWire("melody"))
    }

    @Test fun defaultsMatchUpstream() {
        val c = GenerationConfig()
        assertEquals(Sampling(0.7, 0.9, 30, 1.005, 100, 32, 4096), c.abc)
        assertEquals(Sampling(1.0, 0.95, 100, 1.2, 50, 200, 9000), c.semantic)
        assertEquals(32, c.odeSteps)
    }

    @Test fun chunkRanges() {
        val size = (YuE2Tokens.CONTEXT - 1000 - 3) / 2
        val r = YuE2Prompt.chunkRanges(size * 2 + 5, 1000)
        assertEquals(listOf(0 until size, size until 2 * size, 2 * size until 2 * size + 5), r)
    }
}
