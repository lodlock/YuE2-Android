package com.postcog.yue2.runtime.models

import com.postcog.yue2.core.diag.Diagnostics
import com.postcog.yue2.core.models.ModelAsset
import com.postcog.yue2.core.models.ModelManifest
import com.postcog.yue2.core.models.ModelSource
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Installs pinned model files into [dir]. Nothing is fetched unless the user asks: [download]
 * resumes an interrupted transfer (HTTP Range), and every file, downloaded or imported, is accepted
 * only when its size and SHA-256 match the manifest. A verified file gets a small marker next to it
 * (hash, size, mtime) so it is not re-hashed on every launch; any change to the file voids it.
 */
public class ModelInstaller(public val dir: File, private val diag: Diagnostics) {
    public sealed interface Status {
        public data object Missing : Status
        public data class Partial(val bytes: Long) : Status
        /** File present with the right size but not hashed yet (e.g. copied in by hand). */
        public data object Unverified : Status
        public data object Installed : Status
    }

    public enum class Phase { TRANSFER, HASH }

    /** Called with bytes done and the total (-1 if unknown); return true from [Cancel] to stop. */
    public fun interface Progress { public fun update(phase: Phase, done: Long, total: Long) }
    public fun interface Cancel { public fun requested(): Boolean }
    public class Cancelled : IOException("cancelled")

    init { dir.mkdirs() }

    public fun file(asset: ModelAsset): File = File(dir, asset.fileName)
    private fun part(asset: ModelAsset) = File(dir, asset.fileName + ".part")
    private fun marker(asset: ModelAsset) = File(dir, asset.fileName + ".verified")

    public fun status(asset: ModelAsset): Status {
        val f = file(asset)
        if (f.isFile) {
            if (f.length() != asset.sizeBytes) return Status.Unverified
            return if (marker(asset).takeIf { it.isFile }?.readText()?.trim() == markerText(asset, f)) Status.Installed else Status.Unverified
        }
        val p = part(asset)
        return if (p.isFile && p.length() > 0) Status.Partial(p.length()) else Status.Missing
    }

    public fun installed(asset: ModelAsset): Boolean = status(asset) == Status.Installed

    public fun freeBytes(): Long = dir.usableSpace

    public fun download(asset: ModelAsset, source: ModelSource = ModelManifest.SOURCE, progress: Progress, cancel: Cancel) {
        diag.step("model.download", mapOf("asset" to asset.id, "bytes" to asset.sizeBytes, "repo" to source.repo, "revision" to source.revision)) {
            val target = file(asset)
            if (installed(asset)) { put("result", "already installed"); return@step }
            val p = part(asset)
            if (target.isFile && !p.exists()) target.renameTo(p) // re-check an unverified file by resuming it
            var have = if (p.isFile) p.length() else 0L
            if (have > asset.sizeBytes) { p.delete(); have = 0 }
            val needed = asset.sizeBytes - have
            if (freeBytes() < needed + 64L * 1024 * 1024) {
                throw IOException("not enough free space: need ${mb(needed)} MB, have ${mb(freeBytes())} MB")
            }
            put("resume_from", have)
            if (have < asset.sizeBytes) {
                val conn = (URL(source.url(asset)).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 30_000
                    readTimeout = 60_000
                    setRequestProperty("User-Agent", "YuE2-Android")
                    if (have > 0) setRequestProperty("Range", "bytes=$have-")
                }
                try {
                    val code = conn.responseCode
                    put("http_status", code)
                    put("final_host", conn.url.host)
                    when {
                        code == 206 -> Unit
                        code == 200 -> { if (have > 0) { put("range_ignored", true); have = 0 } }
                        code == 416 && have == asset.sizeBytes -> Unit
                        else -> throw IOException("HTTP $code from ${conn.url.host}")
                    }
                    if (code == 200 || code == 206) {
                        RandomAccessFile(p, "rw").use { out ->
                            out.setLength(have)
                            out.seek(have)
                            conn.inputStream.use { input ->
                                val buf = ByteArray(1 shl 20)
                                var last = 0L
                                while (true) {
                                    if (cancel.requested()) throw Cancelled()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    have += n
                                    if (have - last >= 8L * 1024 * 1024) { progress.update(Phase.TRANSFER, have, asset.sizeBytes); last = have }
                                }
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
            put("downloaded_bytes", have)
            if (p.length() != asset.sizeBytes) throw IOException("incomplete: ${p.length()} of ${asset.sizeBytes} bytes; try again to resume")
            progress.update(Phase.TRANSFER, asset.sizeBytes, asset.sizeBytes)
            accept(asset, p, progress, cancel)
        }
    }

    /** Copies a user-chosen file in; it is identified by size and SHA-256 against the manifest. */
    public fun import(input: InputStream, declaredSize: Long?, progress: Progress, cancel: Cancel): ModelAsset =
        diag.step("model.import", mapOf("declared_bytes" to declaredSize)) {
            if (declaredSize != null && ModelManifest.ALL.none { it.sizeBytes == declaredSize }) {
                throw IOException("this file (${declaredSize} bytes) is not one of the pinned model files")
            }
            if (declaredSize != null && freeBytes() < declaredSize + 64L * 1024 * 1024) {
                throw IOException("not enough free space: need ${mb(declaredSize)} MB, have ${mb(freeBytes())} MB")
            }
            val tmp = File(dir, "import.part")
            val md = MessageDigest.getInstance("SHA-256")
            var n = 0L
            try {
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    var last = 0L
                    while (true) {
                        if (cancel.requested()) throw Cancelled()
                        val r = input.read(buf)
                        if (r < 0) break
                        out.write(buf, 0, r); md.update(buf, 0, r); n += r
                        if (n - last >= 8L * 1024 * 1024) { progress.update(Phase.TRANSFER, n, declaredSize ?: -1); last = n }
                    }
                }
                val sha = hex(md.digest())
                put("bytes", n); put("sha256", sha)
                val asset = ModelManifest.match(n, sha)
                    ?: throw IOException("not a pinned model file (size $n, sha256 ${sha.take(12)}…)")
                put("asset", asset.id)
                val target = file(asset)
                target.delete(); part(asset).delete()
                if (!tmp.renameTo(target)) throw IOException("could not move the imported file into place")
                marker(asset).writeText(markerText(asset, target))
                asset
            } finally {
                tmp.delete()
            }
        }

    /** Re-hashes an installed or unverified file. */
    public fun verify(asset: ModelAsset, progress: Progress, cancel: Cancel): Unit =
        diag.step("model.verify", mapOf("asset" to asset.id)) {
            val f = file(asset)
            if (!f.isFile) throw IOException("${asset.fileName} is not installed")
            marker(asset).delete()
            val p = part(asset)
            if (!f.renameTo(p)) throw IOException("could not prepare ${asset.fileName} for verification")
            accept(asset, p, progress, cancel)
        }

    public fun delete(asset: ModelAsset) {
        val freed = listOf(file(asset), part(asset), marker(asset)).sumOf { if (it.isFile) it.length().also { _ -> it.delete() } else 0L }
        diag.info("model.delete", "deleted ${asset.fileName}", mapOf("asset" to asset.id, "freed_bytes" to freed))
    }

    private fun accept(asset: ModelAsset, p: File, progress: Progress, cancel: Cancel) {
        val started = System.currentTimeMillis()
        val sha = sha256(p, progress, cancel)
        val ms = System.currentTimeMillis() - started
        if (!sha.equals(asset.sha256, ignoreCase = true)) {
            p.delete()
            diag.error("model.hash", "SHA-256 mismatch; file removed", mapOf("asset" to asset.id, "got" to sha, "want" to asset.sha256, "hash_ms" to ms))
            throw IOException("SHA-256 mismatch for ${asset.fileName}; the file was removed")
        }
        val target = file(asset)
        target.delete()
        if (!p.renameTo(target)) throw IOException("could not move ${asset.fileName} into place")
        marker(asset).writeText(markerText(asset, target))
        diag.info("model.hash", "SHA-256 verified", mapOf("asset" to asset.id, "sha256" to sha, "hash_ms" to ms))
    }

    private fun sha256(f: File, progress: Progress, cancel: Cancel): String {
        val md = MessageDigest.getInstance("SHA-256")
        val total = f.length()
        var done = 0L
        var last = 0L
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                if (cancel.requested()) throw Cancelled()
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n); done += n
                if (done - last >= 32L * 1024 * 1024) { progress.update(Phase.HASH, done, total); last = done }
            }
        }
        return hex(md.digest())
    }

    private fun markerText(asset: ModelAsset, f: File) = "${asset.sha256} ${f.length()} ${f.lastModified()}"

    private companion object {
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun mb(b: Long) = b / (1024 * 1024)
    }
}
