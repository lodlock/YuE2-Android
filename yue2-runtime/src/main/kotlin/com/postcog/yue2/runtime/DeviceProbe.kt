package com.postcog.yue2.runtime

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import java.io.File

/** What the phone is, and what it offers for running YuE2: CPU, memory, storage, GPU and NPU. */
public object DeviceProbe {

    /** Qualcomm SoCs whose Hexagon version is documented (by GenieX and Hexagon build targets). */
    public data class KnownSoc(val model: String, val name: String, val hexagon: String, val genieXOfficial: Boolean)

    public val KNOWN_SOCS: List<KnownSoc> = listOf(
        KnownSoc("SM8550", "Snapdragon 8 Gen 2", "v73", false),
        KnownSoc("SM8650", "Snapdragon 8 Gen 3", "v75", false),
        KnownSoc("SM8750", "Snapdragon 8 Elite", "v79", true),
        KnownSoc("SM8850", "Snapdragon 8 Elite Gen 5", "v81", true),
    )

    public data class Report(val data: Map<String, Any?>, val npu: NpuProbe.Result, val verdict: List<String>)

    private fun readSys(path: String): String? = try {
        File(path).readText().trim().ifEmpty { null }
    } catch (t: Throwable) {
        null
    }

    private fun exists(path: String): Boolean = try { File(path).exists() } catch (t: Throwable) { false }

    public fun socModel(): String? = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeIf { it != Build.UNKNOWN } else null

    public fun collect(context: Context, npu: NpuProbe.Result): Report {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val stat = StatFs(context.filesDir.absolutePath)
        val socModel = socModel()
        val known = KNOWN_SOCS.firstOrNull { it.model.equals(socModel, ignoreCase = true) }

        val cpus = (0 until Runtime.getRuntime().availableProcessors()).map { i ->
            readSys("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")?.toLongOrNull()?.let { it / 1000 }
        }
        val pm = context.packageManager
        val vulkanLevel = pm.systemAvailableFeatures.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }?.version
        val publicLibs = readSys("/vendor/etc/public.libraries.txt")?.lines()?.map { it.trim() }
            ?.filter { it.isNotEmpty() && !it.startsWith("#") }

        val data = linkedMapOf<String, Any?>(
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "device" to Build.DEVICE,
            "board" to Build.BOARD,
            "hardware" to Build.HARDWARE,
            "soc_manufacturer" to if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else null,
            "soc_model" to socModel,
            "soc_known_as" to known?.name,
            "soc_id_sysfs" to readSys("/sys/devices/soc0/soc_id"),
            "soc_machine_sysfs" to readSys("/sys/devices/soc0/machine"),
            "android_release" to Build.VERSION.RELEASE,
            "sdk_int" to Build.VERSION.SDK_INT,
            "security_patch" to Build.VERSION.SECURITY_PATCH,
            "kernel" to System.getProperty("os.version"),
            "abis" to Build.SUPPORTED_ABIS.toList(),
            "cpu_cores" to cpus.size,
            "cpu_max_mhz" to cpus,
            "ram_total_mb" to mem.totalMem / (1024 * 1024),
            "ram_available_mb" to mem.availMem / (1024 * 1024),
            "low_ram_threshold_mb" to mem.threshold / (1024 * 1024),
            "app_memory_class_mb" to am.memoryClass,
            "app_large_memory_class_mb" to am.largeMemoryClass,
            "storage_free_mb" to stat.availableBytes / (1024 * 1024),
            "storage_total_mb" to stat.totalBytes / (1024 * 1024),
            "vulkan_hw_version" to vulkanLevel?.let { "%d.%d.%d".format(it shr 22, (it shr 12) and 0x3FF, it and 0xFFF) },
            "opencl_lib_present" to (exists("/vendor/lib64/libOpenCL.so") || exists("/system/vendor/lib64/libOpenCL.so")),
            "cdsprpc_lib_present" to (exists("/vendor/lib64/libcdsprpc.so") || exists("/system/vendor/lib64/libcdsprpc.so")),
            "vendor_public_libraries" to publicLibs,
            "npu" to npu.toMap(),
        )
        return Report(data, npu, verdict(socModel, known, npu, mem.totalMem))
    }

    /** Plain-language findings, shown in the app and logged with the report. */
    public fun verdict(socModel: String?, known: KnownSoc?, npu: NpuProbe.Result, totalRam: Long): List<String> {
        val out = ArrayList<String>()
        out += "SoC: ${socModel ?: "unknown"}${known?.let { " (${it.name})" } ?: ""}"
        when {
            !npu.probeLoaded -> out += "NPU probe library did not load: ${npu.error}"
            !npu.fastRpcAvailable -> out += "FastRPC (libcdsprpc.so) not available to apps: ${npu.error ?: "no detail"}"
            !npu.cdspPresent -> out += "FastRPC answers, but reports no compute DSP (cDSP)"
            else -> {
                out += "Hexagon NPU: ${npu.hexagonArch ?: "version not reported"}, " +
                    "HVX contexts ${npu.hvxContexts ?: "?"}, VTCM ${npu.vtcmBytes?.let { "${it / (1024 * 1024)} MB" } ?: "?"}, " +
                    "unsigned PD ${if (npu.unsignedPd) "yes" else "no"}, " +
                    "HMX ${if (npu.hmxReported) "reported" else "not reported by FastRPC (not proof of absence)"}"
                if (known != null && npu.hexagonArch != null && known.hexagon != npu.hexagonArch) {
                    out += "Note: ${known.name} is listed as ${known.hexagon}, the phone reports ${npu.hexagonArch}"
                }
                val arch = npu.hexagonArchNumber
                if (arch != null && arch >= 73 && npu.unsignedPd) {
                    out += "Custom NPU kernels: possible (v73+ with unsigned PD)"
                } else {
                    out += "Custom NPU kernels: unlikely (needs v73+ and unsigned PD)"
                }
            }
        }
        out += when {
            known?.genieXOfficial == true -> "GenieX: SoC is on GenieX's official Android list"
            npu.hexagonArch == "v81" || npu.hexagonArch == "v79" ->
                "GenieX: SoC not on the official list, but its Hexagon version matches a listed SoC; needs testing"
            else -> "GenieX: SoC not on the official Android list (SM8750, SM8850); needs testing"
        }
        val gb = totalRam / (1024.0 * 1024 * 1024)
        out += "RAM: %.1f GB%s".format(gb, if (gb < 7.5) " — tight for YuE2-3B plus its decoder" else "")
        return out
    }
}
