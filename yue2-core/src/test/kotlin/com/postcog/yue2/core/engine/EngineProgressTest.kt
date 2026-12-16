package com.postcog.yue2.core.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lines in the exact formats printed by yue2.cpp at the pinned commit. */
class EngineProgressTest {
    private fun p(l: String) = EngineProgressParser.parse(l)

    @Test fun stagesInOrder() {
        assertEquals(EngineStage.START, p("[Engine] yue2.cpp 1c5453a, max_seq 4096")!!.stage)
        assertEquals(EngineStage.LOAD_LM, p("[Store] Load LM: 812 ms")!!.stage)
        assertEquals(EngineStage.LOAD_LM, p("[Load] LM backend: CPU (CPU threads: 4)")!!.stage)
        assertEquals(EngineStage.SEMANTIC, p("[AR] Semantic prefill: 912 ms, CFG=1.00, top_k=100, budget=750, songs=1, batch=1")!!.stage)
        val step = p("[AR] Semantic 300/750")!!
        assertEquals(EngineStage.SEMANTIC, step.stage)
        assertEquals(0.4, step.fraction)
        assertEquals(EngineStage.PLAN, p("[AR] Score 100/4096")!!.stage)
        assertEquals(EngineStage.LOAD_NAR, p("[Store] Load NAR: 400 ms")!!.stage)
        val nar = p("[NAR] Step 8/32, 1234 ms")!!
        assertEquals(EngineStage.NAR, nar.stage)
        assertEquals(0.25, nar.fraction)
        assertEquals(EngineStage.LOAD_VAE, p("[Load] VAE backend: CPU (shared)")!!.stage)
        assertEquals(EngineStage.VAE, p("[VAE] Graph: 900 nodes, T_latent=750")!!.stage)
        assertEquals(EngineStage.DONE, p("[Pipeline] Done: 1 tracks, 30.0 s of audio in 600.0 s (0.1x realtime)")!!.stage)
    }

    @Test fun transcriberStages() {
        fun stage(l: String) = EngineProgressParser.parse(l)?.stage
        assertEquals(EngineStage.LOAD_TRANSCRIBER, stage("[Engine] transcriber on the CPU"))
        assertEquals(EngineStage.LISTEN, stage("[SheetSage] Window 0: 0.0 s to 160.4 s, accepting to 160.4 s"))
        assertEquals(EngineStage.TRANSCRIBE, stage("[SheetSage] Encoded: 7500 frames, 5521 nodes, 49146 ms"))
        assertEquals(null, EngineProgressParser.parse("[SheetSage] Decoding 200/5120")!!.fraction)
    }

    @Test fun problemsAndUnknownLines() {
        assertTrue(p("[NAR] FATAL: failed to allocate weights")!!.problem)
        assertTrue(p("[AR] Cancelled at step 300")!!.problem)
        assertNull(p("[WeightCtx] Loaded 311 tensors, 1542.4 MB into backend"))
    }
}

class EngineLineRedactorTest {
    @Test fun songTextIsNotLogged() {
        assertEquals("[BPE] WARNING: unknown token <redacted 5 bytes>", EngineLineRedactor.redact("[BPE] WARNING: unknown token 'Ember'"))
        assertEquals("[NAR] Step 1/32, 5 ms", EngineLineRedactor.redact("[NAR] Step 1/32, 5 ms"))
    }
}
