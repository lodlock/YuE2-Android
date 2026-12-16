package com.postcog.yue2.core.models

/** One downloadable model file, pinned to an exact revision, size and SHA-256. */
public data class ModelAsset(
    val id: String,
    val fileName: String,
    val role: Role,
    val sizeBytes: Long,
    val sha256: String,
    val description: String,
) {
    public enum class Role { BACKBONE, VAE, TRANSCRIBER }
}

/** Where a set of assets comes from. Hugging Face is one source; the app also imports local files. */
public data class ModelSource(
    val name: String,
    val repo: String,
    val revision: String,
    val license: String,
    val baseUrl: String = "https://huggingface.co",
) {
    public fun url(asset: ModelAsset): String = "$baseUrl/$repo/resolve/$revision/${asset.fileName}"
}

/**
 * The YuE2 GGUF release that yue2.cpp (pinned submodule, commit 1c5453a) reads. Sizes and SHA-256
 * values were read from the Hugging Face API at the pinned revision on 15 Dec 2026.
 */
public object ModelManifest {
    public val SOURCE: ModelSource = ModelSource(
        name = "Serveurperso/YuE2-GGUF (Hugging Face)",
        repo = "Serveurperso/YuE2-GGUF",
        revision = "e630f2b8f6aedf8254c3186438633c1b5eeaf80a",
        license = "CC BY-NC 4.0 (YuE2 weights by m-a-p): generated music is for non-commercial use",
    )

    public val BACKBONE_Q5_K_M: ModelAsset = ModelAsset(
        "yue2-3b-q5_k_m", "YuE2-3B-Q5_K_M.gguf", ModelAsset.Role.BACKBONE, 2_622_936_832L,
        "cd3efd250b734a229172800f08f33a893ad1f66b521666e176cdae4a0729b281",
        "YuE2-3B backbone, Q5_K_M (smallest; recommended for phones)",
    )
    public val BACKBONE_Q6_K: ModelAsset = ModelAsset(
        "yue2-3b-q6_k", "YuE2-3B-Q6_K.gguf", ModelAsset.Role.BACKBONE, 2_943_331_072L,
        "42068d5e57713df11b9f6a5a3751072d9bbefe231d1d088f9c100e026ffa4ef9",
        "YuE2-3B backbone, Q6_K",
    )
    public val BACKBONE_Q8_0: ModelAsset = ModelAsset(
        "yue2-3b-q8_0", "YuE2-3B-Q8_0.gguf", ModelAsset.Role.BACKBONE, 3_810_232_064L,
        "41121ce97786d7795a325bcf123ca196956c03bb252c9e75384cfc1f2fc19e6b",
        "YuE2-3B backbone, Q8_0 (near lossless, largest)",
    )
    public val VAE_F32: ModelAsset = ModelAsset(
        "yue2-vae-f32", "YuE2-Vae-F32.gguf", ModelAsset.Role.VAE, 530_497_344L,
        "93e49dfb1970e89ad64cacb17cf13b5d05f6bb30ef7ed3adae3050bcb728638a",
        "YuE2 VAE (audio decoder), F32",
    )

    /** The two files that turn a recording into an ABC score. Optional; SheetSage2 loads MERT from beside it. */
    public val MERT_Q8_0: ModelAsset = ModelAsset(
        "mert-v2-fullsong-q8_0", "MERT-v2-FullSong-Q8_0.gguf", ModelAsset.Role.TRANSCRIBER, 902_283_712L,
        "35a6032ec7e8123c02becdefc7bfe10a3adb33faa8a1951dc0af864b4494b8ef",
        "Optional, for scores from recordings (1 of 2): MERT v2 audio encoder, Q8_0",
    )
    public val SHEETSAGE2_Q8_0: ModelAsset = ModelAsset(
        "sheetsage2-q8_0", "SheetSage2-Q8_0.gguf", ModelAsset.Role.TRANSCRIBER, 105_629_856L,
        "95d8fa8761753b4833782a52b68d5c0afa3bd3cfbc03d3dcbbf8ded0c13f611e",
        "Optional, for scores from recordings (2 of 2): SheetSage2 transcriber, Q8_0",
    )

    public val TRANSCRIBER: List<ModelAsset> = listOf(MERT_Q8_0, SHEETSAGE2_Q8_0)
    public val BACKBONES: List<ModelAsset> = listOf(BACKBONE_Q5_K_M, BACKBONE_Q6_K, BACKBONE_Q8_0)
    public val ALL: List<ModelAsset> = BACKBONES + VAE_F32 + TRANSCRIBER

    public fun byId(id: String): ModelAsset? = ALL.firstOrNull { it.id == id }

    /** Identifies an asset from an imported file by its exact size and hash. */
    public fun match(sizeBytes: Long, sha256: String): ModelAsset? =
        ALL.firstOrNull { it.sizeBytes == sizeBytes && it.sha256.equals(sha256, ignoreCase = true) }
}
