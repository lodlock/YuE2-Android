package com.postcog.yue2.lab

import android.app.Application
import android.os.Build
import com.postcog.yue2.runtime.DiagnosticsStore

class LabApp : Application(), com.postcog.yue2.runtime.studio.Yue2Host {
    lateinit var store: DiagnosticsStore
        private set
    lateinit var jobs: Jobs
        private set

    override fun onCreate() {
        super.onCreate()
        // The engine service runs in its own process (":yue2engine") of this same app; it needs no
        // app state, and must not open a diagnostics session or prune the logs of the real one.
        if (getProcessName() != packageName) return
        store = DiagnosticsStore(this)
        store.installCrashHandler()
        val d = store.diagnostics
        d.info(
            "app_start", "YuE2 Lab started",
            linkedMapOf(
                "version" to BuildConfig.VERSION_NAME,
                "build" to BuildConfig.BUILD_NUMBER,
                "commit" to BuildConfig.GIT_SHA,
                "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
                "sdk_int" to Build.VERSION.SDK_INT,
            ),
        )
        runCatching { store.previousSession() }.onSuccess { prev ->
            when {
                prev == null -> d.info("previous_session", "No earlier session")
                prev.endedCleanly -> d.info("previous_session", "Earlier session ended cleanly", mapOf("id" to prev.id, "events" to prev.events))
                else -> d.warn(
                    "previous_session", "Earlier session did NOT end cleanly",
                    mapOf("id" to prev.id, "events" to prev.events, "unfinished_steps" to prev.unfinishedSteps, "crashes" to prev.crashes),
                )
            }
        }.onFailure { d.error("previous_session", "Could not read earlier session", mapOf("error" to it.toString())) }
        runCatching { store.prune() }
        jobs = Jobs(this, d, this)
    }

    // ---- Yue2Host: YuE2 Lab's own storage and notification ----

    override val storageDir: java.io.File get() = filesDir
    private var keptAlive = false

    override fun keepAlive(active: Boolean, status: String) {
        when {
            active && !keptAlive -> KeepAliveService.start(this, jobs)
            active -> KeepAliveService.update(this, jobs)
            else -> stopService(android.content.Intent(this, KeepAliveService::class.java))
        }
        keptAlive = active
    }
}
