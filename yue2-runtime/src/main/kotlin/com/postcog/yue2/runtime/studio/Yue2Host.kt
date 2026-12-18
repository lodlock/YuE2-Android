package com.postcog.yue2.runtime.studio

import java.io.File

/** The YuE2 module's public API (this package). The version changes whenever something here changes in a way a host would notice. */
object Yue2Api {
    const val VERSION: Int = 1
}

/**
 * What a host app gives the YuE2 module ([Yue2Studio]). The standalone YuE2 Lab is one host; LODNARB is to be another.
 */
interface Yue2Host {
    /** A private folder of the host's for models (`models/`, several GB) and songs (`outputs/`). */
    val storageDir: File

    /**
     * Called on the main thread when the module starts or stops needing to run in the background ([active]), and when the
     * status line changes while it does. The host keeps its process alive meanwhile, typically with a foreground service
     * that shows [status]; Android allows starting one only while the host is in the foreground, which is when jobs start.
     */
    fun keepAlive(active: Boolean, status: String)

    /**
     * Whether a song may start now. Null: yes. Otherwise the reason it must wait, for example that the host's own model uses
     * the NPU: a queued song then waits and is asked about again, a song started by hand is not started.
     */
    fun admit(kind: Yue2JobKind): String? = null
}

enum class Yue2JobKind { SONG, SCORE_FROM_RECORDING }
