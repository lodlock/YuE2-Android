package com.postcog.yue2.runtime.engine

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * Samples, while a job runs, what decides its speed: how many cores the engine process actually
 * keeps busy, its memory, core clocks, the thermal state and the app's priority. Each sample is a
 * plain map for the diagnostics log. Reads only this app's own processes and public system state.
 */
public class EngineMonitor(private val context: Context) {
    private val tick = Os.sysconf(OsConstants._SC_CLK_TCK).coerceAtLeast(1)
    private val cores = Runtime.getRuntime().availableProcessors()
    private var lastCpuTicks: Long? = null
    private var lastWall: Long = 0

    public fun enginePid(): Int? {
        val am = context.getSystemService(ActivityManager::class.java)
        return am.runningAppProcesses?.firstOrNull { it.processName.endsWith(":yue2engine") }?.pid
    }

    public fun sample(): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        val pid = enginePid()
        out["engine_pid"] = pid
        if (pid != null) {
            runCatching {
                val stat = File("/proc/$pid/stat").readText()
                val fields = stat.substring(stat.lastIndexOf(')') + 2).split(' ')
                val ticks = fields[11].toLong() + fields[12].toLong() // utime + stime
                val now = System.nanoTime()
                lastCpuTicks?.let { prev ->
                    val cpuS = (ticks - prev).toDouble() / tick
                    val wallS = (now - lastWall) / 1e9
                    if (wallS > 0) out["busy_cores"] = Math.round(cpuS / wallS * 100) / 100.0
                }
                lastCpuTicks = ticks; lastWall = now
                out["engine_threads"] = fields[17].toInt()
            }.onFailure { out["proc_stat"] = "unreadable" }
            runCatching {
                File("/proc/$pid/status").readLines().forEach { l ->
                    when {
                        l.startsWith("VmRSS:") -> out["rss_mb"] = l.split(Regex("\\s+"))[1].toLong() / 1024
                        l.startsWith("VmHWM:") -> out["peak_rss_mb"] = l.split(Regex("\\s+"))[1].toLong() / 1024
                    }
                }
            }
        }
        val freqs = (0 until cores).map { c ->
            runCatching { File("/sys/devices/system/cpu/cpu$c/cpufreq/scaling_cur_freq").readText().trim().toLong() / 1000 }.getOrNull()
        }
        out["cpu_mhz"] = if (freqs.all { it == null }) "unreadable" else freqs
        val pm = context.getSystemService(PowerManager::class.java)
        out["thermal_status"] = if (Build.VERSION.SDK_INT >= 29) thermalName(pm.currentThermalStatus) else null
        if (Build.VERSION.SDK_INT >= 30) {
            val h = pm.getThermalHeadroom(10)
            if (!h.isNaN()) out["thermal_headroom"] = Math.round(h * 100) / 100.0
        }
        out["power_save"] = pm.isPowerSaveMode
        out["screen_on"] = pm.isInteractive
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { b ->
            out["battery_c"] = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1000) / 10.0
            out["charging"] = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        }
        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        out["avail_mb"] = mi.availMem / (1024 * 1024)
        out["low_memory"] = mi.lowMemory
        val me = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        out["app_importance"] = me.importance
        return out
    }

    private fun thermalName(s: Int) = when (s) {
        PowerManager.THERMAL_STATUS_NONE -> "none"
        PowerManager.THERMAL_STATUS_LIGHT -> "light"
        PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
        PowerManager.THERMAL_STATUS_SEVERE -> "severe"
        PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
        else -> "unknown($s)"
    }
}
