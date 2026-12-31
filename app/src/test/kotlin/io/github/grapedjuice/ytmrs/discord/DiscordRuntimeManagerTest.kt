package io.github.grapedjuice.ytmrs.discord

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DiscordRuntimeManagerTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val names = listOf(
        DiscordRuntimeManager.LIB_SDK_NAME,
        DiscordRuntimeManager.LIB_JNI_NAME,
        DiscordRuntimeManager.DEX_NAME,
    )

    /** A component zip with random content, so that half of it is really half of the files. */
    private fun zipOf(entries: List<String>): ByteArray {
        val random = Random(1)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(random.nextBytes(4096))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** A manager that takes [bytes] for the component this build expects. */
    private fun managerFor(bytes: ByteArray) = object : DiscordRuntimeManager(context) {
        override fun expectedSha256(): String? = sha256(bytes)
    }

    private fun failure(block: suspend () -> Unit): DiscordDownloadException =
        assertThrows(DiscordDownloadException::class.java) { runBlocking { block() } }

    private fun install(manager: DiscordRuntimeManager, bytes: ByteArray): Boolean =
        runBlocking { manager.installFromZipBytes(bytes, sha256(bytes)) }

    private fun hashFile(manager: DiscordRuntimeManager) = File(manager.runtimeDir, "component.sha256")

    private fun assertNoTmpFiles(manager: DiscordRuntimeManager) {
        val left = manager.runtimeDir.list().orEmpty().filter { it.endsWith(".tmp") }
        assertTrue("Left behind: $left", left.isEmpty())
    }

    @Test
    fun goodZipInstallsReadOnly() {
        val bytes = zipOf(names)
        val manager = managerFor(bytes)

        assertTrue(install(manager, bytes))
        assertTrue(manager.isInstalled())
        assertFalse(manager.sdkLibraryFile.canWrite())
        assertFalse(manager.jniLibraryFile.canWrite())
        assertFalse(manager.dexFile.canWrite())
        assertNoTmpFiles(manager)

        // Again over the read-only files.
        assertTrue(install(manager, bytes))
    }

    @Test
    fun wrongHashIsNotWorthARetry() {
        val bytes = zipOf(names)
        val manager = managerFor(bytes)

        val e = failure { manager.installFromZipBytes(bytes, "0".repeat(64)) }

        assertFalse(e.retry)
        assertFalse(manager.isInstalled())
    }

    @Test
    fun missingFileIsNotInstalledEvenOverAnOldInstall() {
        val good = zipOf(names)
        val partial = zipOf(names - DiscordRuntimeManager.LIB_JNI_NAME)
        val manager = managerFor(partial)
        install(manager, good)

        val e = failure { manager.installFromZipBytes(partial, sha256(partial)) }

        assertFalse(e.retry)
        assertFalse(manager.isInstalled())
        assertFalse(hashFile(manager).exists())
        assertNoTmpFiles(manager)
    }

    @Test
    fun failedUnpackingLeavesNoHashAndNoTmpFile() {
        val good = zipOf(names)
        val manager = managerFor(good)
        install(manager, good)
        assertTrue(manager.isInstalled())
        // Ends in the middle of the second file.
        val cut = good.copyOf(good.size / 2)

        val e = failure { manager.installFromZipBytes(cut, sha256(cut)) }

        assertFalse(e.retry)
        assertFalse(hashFile(manager).exists())
        assertFalse(manager.isInstalled())
        assertNoTmpFiles(manager)
    }

    @Test
    fun failuresBeforeAnyConnectionAreNotWorthARetry() {
        val manager = DiscordRuntimeManager(context)

        assertFalse(failure { manager.downloadAndInstall("http://example.com/a.zip") }.retry)
        assertFalse(failure { manager.downloadAndInstall(expectedSha256 = null) }.retry)
    }

    @Test
    fun onlyTimeoutsLimitsAndServerErrorsAreRetried() {
        listOf(408, 429, 500, 502, 503, 599).forEach {
            assertTrue("HTTP $it", DiscordRuntimeManager.retryableStatus(it))
        }
        listOf(301, 400, 401, 403, 404, 410, 416).forEach {
            assertFalse("HTTP $it", DiscordRuntimeManager.retryableStatus(it))
        }
    }

    @Test
    fun brokenOrShortTransfersAreRetried() {
        val manager = DiscordRuntimeManager(context)
        val body = byteArrayOf(1, 2, 3, 4)
        val breaking = object : InputStream() {
            override fun read(): Int = throw IOException("Connection reset")
        }

        assertArrayEquals(body, manager.receive(4L, { ByteArrayInputStream(body) }))
        assertArrayEquals(body, manager.receive(-1L, { ByteArrayInputStream(body) }))
        assertTrue(failure { manager.receive(8L, { ByteArrayInputStream(body) }) }.retry)
        assertTrue(failure { manager.receive(4L, { breaking }) }.retry)
        assertTrue(failure { manager.receive(4L, { throw IOException("Refused") }) }.retry)
    }

    @Test
    fun aBodyOverTheSizeLimitIsNotRetried() {
        val manager = DiscordRuntimeManager(context)
        val tooLarge = ByteArray(20 * 1024 * 1024 + 1)

        assertFalse(failure { manager.receive(-1L, { ByteArrayInputStream(tooLarge) }) }.retry)
    }
}
