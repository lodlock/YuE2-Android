package com.postcog.yue2.runtime.engine

import com.postcog.yue2.core.engine.EndingPlan

/**
 * The JNI binding to yue2.cpp (libyue2engine.so). Blocking; call it on a worker thread, and in
 * the engine process only: see [Yue2EngineService].
 */
internal object NativeEngine {
    /** Receives every line yue2.cpp writes to stderr, as UTF-8 bytes. */
    fun interface LineListener {
        fun onLine(line: ByteArray)
    }

    val loadError: String? = try {
        System.loadLibrary("yue2engine")
        null
    } catch (t: Throwable) {
        "${t.javaClass.simpleName}: ${t.message}"
    }

    @JvmStatic external fun nativeGenerate(
        requestJson: String,
        modelPath: String,
        vaePath: String,
        outBase: String,
        maxSeq: Int,
        cpuThreads: Int,
        deviceMode: String,
        /** First backbone layer on the second NPU session (HTP1); 0 = one session. */
        splitLayer: Int,
        /** First frame where the end token is pushed, and the score's end ([EndingPlan]); 0, 0 = off. */
        endStartFrame: Int,
        endStopFrame: Int,
        /** Frame where the score stops singing for good; an outro that sings is redrawn. 0 = off. */
        outroStartFrame: Int,
        /** The request cut to its last sung section ([EndingPlan.outroRequest]), "" = none, and that section's first frame. */
        outroRequestJson: String,
        outroFromFrame: Int,
        listener: LineListener,
    ): String

    @JvmStatic external fun nativeCancel()

    @JvmStatic external fun nativeVersion(): String
}
