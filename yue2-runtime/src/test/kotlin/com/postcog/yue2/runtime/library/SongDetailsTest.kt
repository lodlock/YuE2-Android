package com.postcog.yue2.runtime.library

import com.postcog.yue2.core.engine.SongFault
import com.postcog.yue2.core.protocol.Cot
import com.postcog.yue2.core.protocol.SongRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SongDetailsTest {
    @Test fun listsWhatTheSongWasMadeFrom() {
        val info = SongLibrary.Info("t", 171.4, "YuE2-3B-Q8_0.gguf", "HTP0", 32, endedItself = true,
            faults = listOf(SongFault("outro", 160.0)), faultsFixed = true, versionOf = "20261216-220000",
            scoreGenerated = false, madeInSeconds = 308.0, restedSeconds = 54.0)
        val base = SongLibrary.Base(SongRequest("folk, alto", "[Verse]\nla", Cot.FULL, 7, "X:1"), 192.0)
        val d = SongDetails.of("20261217-172139", info, base, "mp3").toMap()
        assertEquals("2026-12-17 17:21 in 5:08, with 0:54 of rest for heat", d["Made"])
        assertEquals("2026-12-16 22:00", d["New version of"])
        assertEquals("2:51, ended by the model", d["Length"])
        assertEquals("Sings in the instrumental outro (noticed at 2:40) (all fixed)", d["Problems found"])
        assertEquals("the NPU", d["Ran on"])
        assertEquals("supplied", d["Score"])
        assertEquals("folk, alto", d["Style (prompt)"])
        assertEquals("X:1", d["Score (ABC)"])
        val text = SongDetails.text(SongDetails.of("20261217-172139", info, base, "mp3"))
        assertTrue(text, text.contains("Lyrics:\n[Verse]\nla\n"))
    }

    @Test fun anOldSongShowsWhatIsKnown() {
        val d = SongDetails.of("20261216-010000", null, SongLibrary.Base(SongRequest("s", "l", Cot.OFF, 3), null), "wav").toMap()
        assertEquals(listOf("Made", "Format", "Seed", "Mode", "Score", "Style (prompt)", "Lyrics"), d.keys.toList())
        assertEquals("none", d["Score"])
    }
}
