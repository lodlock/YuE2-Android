package com.postcog.yue2.runtime.models

import com.postcog.yue2.core.diag.Diagnostics
import com.postcog.yue2.core.diag.MemorySink
import com.postcog.yue2.core.models.ModelAsset
import com.postcog.yue2.core.models.ModelSource
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.random.Random

class ModelInstallerTest {
    private val body = Random(7).nextBytes(3 * 1024 * 1024 + 123)
    private val sha = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
    private val asset = ModelAsset("t", "t.gguf", ModelAsset.Role.VAE, body.size.toLong(), sha, "test")
    private val ranges = ArrayList<String?>()
    private var cutAfter = -1 // bytes to send before dropping the connection, -1 = all
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            ranges += range
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            val part = body.copyOfRange(from, body.size)
            ex.responseHeaders.add("Content-Length", part.size.toString())
            ex.sendResponseHeaders(if (range != null) 206 else 200, part.size.toLong())
            try {
                ex.responseBody.use { out -> out.write(part, 0, if (cutAfter >= 0) minOf(cutAfter, part.size) else part.size) }
            } catch (_: IOException) {
            }
            ex.close()
        }
        start()
    }
    private val source = ModelSource("test", "r", "rev", "test", "http://127.0.0.1:${server.address.port}")
    private val dir: File = Files.createTempDirectory("models").toFile()
    private val sink = MemorySink()
    private val installer = ModelInstaller(dir, Diagnostics(sink, "test"))

    @After fun stop() { server.stop(0); dir.deleteRecursively() }

    @Test fun resumesAnInterruptedDownloadAndVerifies() {
        cutAfter = 1024 * 1024
        runCatching { installer.download(asset, source, { _, _, _ -> }, { false }) }
        assertTrue(installer.status(asset) is ModelInstaller.Status.Partial)
        cutAfter = -1
        installer.download(asset, source, { _, _, _ -> }, { false })
        assertEquals(ModelInstaller.Status.Installed, installer.status(asset))
        assertEquals(listOf(null, "bytes=1048576-"), ranges)
        assertTrue(installer.file(asset).readBytes().contentEquals(body))
        assertTrue(sink.snapshot().any { it.step == "model.hash" && it.message == "SHA-256 verified" })
    }

    @Test fun rejectsAFileWithTheWrongHash() {
        val bad = asset.copy(sha256 = "0".repeat(64))
        val e = runCatching { installer.download(bad, source, { _, _, _ -> }, { false }) }.exceptionOrNull()
        assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("SHA-256 mismatch"))
        assertEquals(ModelInstaller.Status.Missing, installer.status(bad))
        assertFalse(installer.file(bad).exists())
    }

    @Test fun anyChangeToAnInstalledFileVoidsTheMarker() {
        installer.download(asset, source, { _, _, _ -> }, { false })
        installer.file(asset).setLastModified(installer.file(asset).lastModified() - 10_000)
        assertEquals(ModelInstaller.Status.Unverified, installer.status(asset))
        installer.verify(asset, { _, _, _ -> }, { false })
        assertEquals(ModelInstaller.Status.Installed, installer.status(asset))
    }

    @Test fun importRejectsUnknownFiles() {
        val e = runCatching { installer.import(body.inputStream(), body.size.toLong(), { _, _, _ -> }, { false }) }.exceptionOrNull()
        assertTrue(e?.message.orEmpty().contains("not one of the pinned model files"))
        val e2 = runCatching { installer.import(body.inputStream(), null, { _, _, _ -> }, { false }) }.exceptionOrNull()
        assertTrue(e2?.message.orEmpty().contains("not a pinned model file"))
        assertFalse(File(dir, "import.part").exists())
    }
}
