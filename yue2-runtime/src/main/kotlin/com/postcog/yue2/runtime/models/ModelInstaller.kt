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
public class ModelInstaller(
    public val dir: File,
    private val diag: Diagnostics,
    /** Files at least this large are fetched over parallel connections. */
    private val parallelMinBytes: Long = 64L * 1024 * 1024,
) {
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
        val done = doneBytes(asset)
        return if (done > 0) Status.Partial(done) else Status.Missing
    }

    public fun installed(asset: ModelAsset): Boolean = status(asset) == Status.Installed

    public fun freeBytes(): Long = dir.usableSpace

    /**
     * Downloads [asset]. Large files are fetched over [connections] parallel HTTP Range requests
     * (one CDN connection is often throttled), each resuming on its own; their progress is kept in
     * a small `.segs` file next to the partial download. A server that ignores Range falls back to
     * one stream. A partial file from a single-stream download resumes as a single stream.
     */
    public fun download(
        asset: ModelAsset,
        source: ModelSource = ModelManifest.SOURCE,
        progress: Progress,
        cancel: Cancel,
        connections: Int = 4,
    ) {
        diag.step("model.download", mapOf("asset" to asset.id, "bytes" to asset.sizeBytes, "repo" to source.repo, "revision" to source.revision)) {
            val target = file(asset)
            if (installed(asset)) { put("result", "already installed"); return@step }
            val p = part(asset)
            val segs = segFile(asset)
            if (target.isFile && !p.exists()) { target.renameTo(p); segs.delete() } // re-check an unverified file
            if (!p.isFile) segs.delete()
            val have = doneBytes(asset)
            val needed = asset.sizeBytes - have
            if (freeBytes() < needed + 64L * 1024 * 1024) {
                throw IOException("not enough free space: need ${mb(needed)} MB, have ${mb(freeBytes())} MB")
            }
            put("resume_from", have)
            val url = source.url(asset)
            val parallel = connections > 1 && asset.sizeBytes >= parallelMinBytes && (segs.isFile || have == 0L)
            val started = System.currentTimeMillis()
            if (parallel) {
                try {
                    downloadSegments(asset, url, p, segs, connections, progress, cancel, this)
                } catch (e: RangeIgnored) {
                    put("range_ignored", true)
                    segs.delete(); p.delete()
                    downloadSingle(asset, url, p, progress, cancel, this)
                }
            } else {
                downloadSingle(asset, url, p, progress, cancel, this)
            }
            val ms = System.currentTimeMillis() - started
            put("transfer_ms", ms)
            if (ms > 0) put("mb_per_s", Math.round((asset.sizeBytes - have) / 1048.576 / ms * 10) / 10.0)
            if (p.length() != asset.sizeBytes || segs.isFile) {
                throw IOException("incomplete: ${doneBytes(asset)} of ${asset.sizeBytes} bytes; try again to resume")
            }
            progress.update(Phase.TRANSFER, asset.sizeBytes, asset.sizeBytes)
            accept(asset, p, progress, cancel)
        }
    }

    private class RangeIgnored : IOException("server ignored the Range request")

    private class Segment(val start: Long, val end: Long, done: Long) {
        @Volatile var done: Long = done
        val length get() = end - start + 1
    }

    private fun segFile(asset: ModelAsset) = File(dir, asset.fileName + ".segs")

    private fun readSegments(f: File): List<Segment>? = runCatching {
        f.readLines().filter { it.isNotBlank() }.map { l ->
            val (a, b, c) = l.trim().split(" ").map(String::toLong)
            Segment(a, b, c)
        }
    }.getOrNull()

    private fun writeSegments(f: File, segs: List<Segment>) {
        val tmp = File(f.path + ".tmp")
        tmp.writeText(segs.joinToString("\n") { "${it.start} ${it.end} ${it.done}" })
        tmp.renameTo(f)
    }

    /** Bytes already on disk for a partial download, whichever way it was being fetched. */
    private fun doneBytes(asset: ModelAsset): Long {
        val p = part(asset)
        if (!p.isFile) return 0
        readSegments(segFile(asset))?.let { list -> return list.sumOf { it.done } }
        return p.length().coerceAtMost(asset.sizeBytes)
    }

    private fun open(url: String, range: String?): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 30_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "YuE2-Android")
            if (range != null) setRequestProperty("Range", range)
        }

    private fun downloadSegments(
        asset: ModelAsset, url: String, p: File, segFile: File, connections: Int,
        progress: Progress, cancel: Cancel, scope: com.postcog.yue2.core.diag.StepScope,
    ) {
        val segs = readSegments(segFile)?.takeIf { l -> l.isNotEmpty() && l.last().end == asset.sizeBytes - 1 && p.isFile }
            ?: run {
                val n = connections.coerceIn(2, 8)
                val size = asset.sizeBytes
                val list = (0 until n).map { i -> Segment(size * i / n, size * (i + 1) / n - 1, 0) }
                RandomAccessFile(p, "rw").use { it.setLength(size) }
                writeSegments(segFile, list)
                list
            }
        scope.put("connections", segs.count { it.done < it.length })
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val hosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val threads = segs.filter { it.done < it.length }.map { seg ->
            Thread({
                try {
                    fetchSegment(url, seg, p, hosts) { stop.get() || cancel.requested() }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                    stop.set(true)
                }
            }, "model-dl-${seg.start}").apply { start() }
        }
        var lastSave = 0L
        while (threads.any { it.isAlive }) {
            threads.first { it.isAlive }.join(500)
            progress.update(Phase.TRANSFER, segs.sumOf { it.done }, asset.sizeBytes)
            val now = System.currentTimeMillis()
            if (now - lastSave > 2000) { writeSegments(segFile, segs); lastSave = now }
        }
        writeSegments(segFile, segs)
        scope.put("final_host", hosts.joinToString())
        if (cancel.requested()) throw Cancelled()
        failure.get()?.let { throw it }
        if (segs.all { it.done == it.length }) segFile.delete()
    }

    private fun fetchSegment(url: String, seg: Segment, p: File, hosts: MutableSet<String>, stopped: () -> Boolean) {
        val from = seg.start + seg.done
        val conn = open(url, "bytes=$from-${seg.end}")
        try {
            val code = conn.responseCode
            hosts += conn.url.host
            if (code == 200) throw RangeIgnored()
            if (code != 206) throw IOException("HTTP $code from ${conn.url.host}")
            RandomAccessFile(p, "rw").use { out ->
                out.seek(from)
                conn.inputStream.use { input ->
                    val buf = ByteArray(256 * 1024)
                    while (seg.done < seg.length) {
                        if (stopped()) return
                        val want = minOf(buf.size.toLong(), seg.length - seg.done).toInt()
                        val n = input.read(buf, 0, want)
                        if (n < 0) throw IOException("connection closed early; try again to resume")
                        out.write(buf, 0, n)
                        seg.done += n
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadSingle(
        asset: ModelAsset, url: String, p: File, progress: Progress, cancel: Cancel,
        scope: com.postcog.yue2.core.diag.StepScope,
    ) {
        var have = if (p.isFile) p.length() else 0L
        if (have > asset.sizeBytes) { p.delete(); have = 0 }
        scope.put("connections", 1)
        if (have >= asset.sizeBytes) return
        val conn = open(url, if (have > 0) "bytes=$have-" else null)
        try {
            val code = conn.responseCode
            scope.put("http_status", code)
            scope.put("final_host", conn.url.host)
            when (code) {
                206 -> Unit
                200 -> if (have > 0) { scope.put("range_ignored", true); have = 0 }
                else -> throw IOException("HTTP $code from ${conn.url.host}")
            }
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
        } finally {
            conn.disconnect()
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
        val freed = listOf(file(asset), part(asset), marker(asset), segFile(asset)).sumOf { if (it.isFile) it.length().also { _ -> it.delete() } else 0L }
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
