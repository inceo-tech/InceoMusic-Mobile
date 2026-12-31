package io.github.grapedjuice.ytmrs.discord

import android.content.Context
import android.os.Build
import android.os.Process
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Why the component is not installed. [retry] is true when only the download itself failed. */
class DiscordDownloadException(message: String, val retry: Boolean, cause: Throwable? = null) :
    IOException(message, cause)

/**
 * Manages the on-demand Discord Social SDK component (`libdiscord_partner_sdk.so`,
 * `libdiscord_jni.so`, and `classes.dex`) outside the base APK.
 */
open class DiscordRuntimeManager(context: Context) {
    private val app = context.applicationContext
    private val abi: String = detectProcessAbi()
    val runtimeDir = File(app.filesDir, "discord/$abi")
    val dexOptDir = File(app.codeCacheDir, "discord/$abi")
    val sdkLibraryFile = File(runtimeDir, LIB_SDK_NAME)
    val jniLibraryFile = File(runtimeDir, LIB_JNI_NAME)
    val dexFile = File(runtimeDir, DEX_NAME)
    private val hashFile = File(runtimeDir, HASH_FILE_NAME)

    fun isSupportedAbi(): Boolean = abi in COMPONENT_HASHES

    open fun expectedSha256(): String? = COMPONENT_HASHES[abi]

    open fun isInstalled(): Boolean {
        val expected = expectedSha256() ?: return false
        if (!sdkLibraryFile.exists() || sdkLibraryFile.length() <= 0L) return false
        if (!jniLibraryFile.exists() || jniLibraryFile.length() <= 0L) return false
        if (!dexFile.exists() || dexFile.length() <= 0L) return false
        val saved = runCatching { hashFile.readText().trim() }.getOrNull() ?: return false
        return saved.equals(expected, ignoreCase = true)
    }

    fun componentAbi(): String = abi

    fun removeSync() {
        runtimeDir.deleteRecursively()
        dexOptDir.deleteRecursively()
    }

    suspend fun remove(): Boolean = withContext(Dispatchers.IO) {
        removeSync()
        true
    }

    /**
     * Downloads the component and installs it. Returns true once it is installed; every
     * failure is a [DiscordDownloadException] that says whether another try can help.
     */
    suspend fun downloadAndInstall(
        url: String = componentUrl(abi),
        expectedSha256: String? = expectedSha256(),
        onProgress: (Float?) -> Unit = {},
    ): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val expected = expectedSha256
                    ?: throw DiscordDownloadException("Unsupported ABI: $abi", retry = false)
                if (!url.startsWith("https://")) {
                    throw DiscordDownloadException("Discord component URL must use HTTPS", retry = false)
                }
                val address = URL(url)
                val conn = transfer { address.openConnection() } as HttpURLConnection
                try {
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 60_000
                    conn.instanceFollowRedirects = true
                    val code = transfer { conn.responseCode }
                    if (code !in 200..299) {
                        throw DiscordDownloadException("HTTP $code", retry = retryableStatus(code))
                    }
                    val total = conn.contentLengthLong
                    if (total > MAX_COMPONENT_BYTES) {
                        throw DiscordDownloadException("Discord component too large ($total bytes)", retry = false)
                    }
                    val bytes = receive(total, { conn.inputStream }) { read ->
                        ensureActive()
                        onProgress(if (total > 0L) (read.toFloat() / total).coerceIn(0f, 1f) else null)
                    }
                    if (!installFromZipBytes(bytes, expected)) {
                        throw DiscordDownloadException("Discord component install failed", retry = false)
                    }
                    true
                } finally {
                    conn.disconnect()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // A cancelled download often ends in some other error: it is still a cancel.
                ensureActive()
                throw t as? DiscordDownloadException
                    ?: DiscordDownloadException(t.message ?: "Discord component download failed", retry = false, cause = t)
            }
        }

    /** Reads the whole body. A transfer that breaks off or ends early can be tried again. */
    internal fun receive(total: Long, source: () -> InputStream, onRead: (Long) -> Unit = {}): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var readTotal = 0L
        val input = transfer(source)
        try {
            while (true) {
                val n = transfer { input.read(buffer) }
                if (n <= 0) break
                readTotal += n
                if (readTotal > MAX_COMPONENT_BYTES) {
                    throw DiscordDownloadException("Discord component exceeded size limit", retry = false)
                }
                out.write(buffer, 0, n)
                onRead(readTotal)
            }
        } finally {
            runCatching { input.close() }
        }
        if (readTotal < total) {
            throw DiscordDownloadException("Discord component download was cut short", retry = true)
        }
        return out.toByteArray()
    }

    /** One step of the transfer itself: only here is an IOException worth another try. */
    private inline fun <T> transfer(step: () -> T): T =
        try {
            step()
        } catch (e: IOException) {
            throw DiscordDownloadException(e.message ?: "Discord component download failed", retry = true, cause = e)
        }

    /**
     * Verifies [expectedSha256] over the downloaded component archive, extracts the
     * runtime files, records the hash, and marks them read-only before loading.
     * Throws [DiscordDownloadException], not worth a retry, when any of that fails.
     */
    suspend fun installFromZipBytes(bytes: ByteArray, expectedSha256: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                unpack(bytes, expectedSha256)
            } catch (e: DiscordDownloadException) {
                throw e
            } catch (t: Throwable) {
                throw DiscordDownloadException(t.message ?: "Discord component install failed", retry = false, cause = t)
            }
            isInstalled()
        }

    private fun unpack(bytes: ByteArray, expectedSha256: String) {
        val actual = sha256Hex(bytes)
        if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
            throw DiscordDownloadException("Discord component checksum mismatch", retry = false)
        }
        runtimeDir.mkdirs()
        dexOptDir.mkdirs()
        val targets = mapOf(
            LIB_SDK_NAME to sdkLibraryFile,
            LIB_JNI_NAME to jniLibraryFile,
            DEX_NAME to dexFile,
        )
        // The hash goes first: files replaced only in part must not pass for a complete install.
        if (hashFile.exists()) {
            hashFile.setWritable(true)
            if (!hashFile.delete()) throw IOException("Could not replace the Discord component")
        }
        val missing = targets.keys.toMutableSet()
        try {
            targets.values.forEach { if (it.exists()) it.setWritable(true) }
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory) {
                        val name = entry.name.substringAfterLast('/')
                        val dest = targets[name]
                        if (dest != null) {
                            val tmp = File(runtimeDir, "$name.tmp")
                            tmp.outputStream().use { out -> zis.copyTo(out) }
                            if (!tmp.renameTo(dest)) {
                                tmp.copyTo(dest, overwrite = true)
                                tmp.delete()
                            }
                            dest.setReadOnly()
                            missing.remove(name)
                        }
                    }
                    zis.closeEntry()
                }
            }
        } finally {
            targets.keys.forEach { File(runtimeDir, "$it.tmp").delete() }
        }
        if (missing.isNotEmpty()) {
            throw DiscordDownloadException("Discord component is missing ${missing.joinToString()}", retry = false)
        }
        hashFile.writeText(actual)
        hashFile.setReadOnly()
    }

    private fun detectProcessAbi(): String {
        val candidates = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        return candidates.firstOrNull { it in COMPONENT_HASHES }
            ?: if (Process.is64Bit()) "arm64-v8a" else "armeabi-v7a"
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val COMPONENT_VERSION = 1
        const val LIB_SDK_NAME = "libdiscord_partner_sdk.so"
        const val LIB_JNI_NAME = "libdiscord_jni.so"
        const val DEX_NAME = "classes.dex"
        private const val HASH_FILE_NAME = "component.sha256"
        private const val MAX_COMPONENT_BYTES = 20L * 1024 * 1024

        val COMPONENT_HASHES = mapOf(
            "arm64-v8a" to "0237a8eef09dba08714dc6fa7cb517fd42a18407e9ce03ee422a4d541ea7ffd1",
            "armeabi-v7a" to "0a80feff1e3f75fd1ba1731fa871a23f3484eed8d4b11358c531ebdb9e5c535c",
            "x86_64" to "152dd699303ec53aaa3828456a3afbbd341f06bc61338a36da9d8357fb5426c8",
            "x86" to "ab4625027114f032b99928c02fb9bb0f75f776572f12986b18cf5c2621085b0d",
        )

        /** A timeout, too many requests or a server error may pass; any other status will not. */
        internal fun retryableStatus(code: Int): Boolean = code == 408 || code == 429 || code in 500..599

        fun componentUrl(abi: String): String =
            "https://files.aerimusic.app/discord/$COMPONENT_VERSION/discord-rpc-$abi.zip"
    }
}
