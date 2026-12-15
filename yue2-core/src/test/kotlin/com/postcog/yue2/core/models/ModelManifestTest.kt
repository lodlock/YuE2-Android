package com.postcog.yue2.core.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelManifestTest {
    @Test fun pinnedAndWellFormed() {
        assertEquals(40, ModelManifest.SOURCE.revision.length)
        for (a in ModelManifest.ALL) {
            assertTrue(Regex("[0-9a-f]{64}").matches(a.sha256), a.id)
            assertTrue(a.sizeBytes > 100_000_000, a.id)
            assertTrue(ModelManifest.SOURCE.url(a).startsWith("https://huggingface.co/Serveurperso/YuE2-GGUF/resolve/e630f2b8"), a.id)
        }
        assertEquals(ModelManifest.ALL.size, ModelManifest.ALL.map { it.id }.toSet().size)
    }

    @Test fun importedFilesAreIdentifiedBySizeAndHash() {
        val v = ModelManifest.VAE_F32
        assertEquals(v, ModelManifest.match(v.sizeBytes, v.sha256.uppercase()))
        assertNull(ModelManifest.match(v.sizeBytes, ModelManifest.BACKBONE_Q8_0.sha256))
    }
}
