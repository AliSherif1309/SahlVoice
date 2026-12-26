package com.sahl.voice

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

private val semanticVersion = Regex(
    """[vV]?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?"""
)

internal fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
    val remote = semanticVersion.matchEntire(remoteTag.trim()) ?: return false
    val current = semanticVersion.matchEntire(currentVersion.trim()) ?: return false
    for (part in 1..3) {
        val comparison = remote.groupValues[part].toBigInteger().compareTo(current.groupValues[part].toBigInteger())
        if (comparison != 0) return comparison > 0
    }
    val remotePre = remote.groupValues[4]
    val currentPre = current.groupValues[4]
    if (remotePre.isEmpty() || currentPre.isEmpty()) return remotePre.isEmpty() && currentPre.isNotEmpty()
    val remoteParts = remotePre.split('.')
    val currentParts = currentPre.split('.')
    for ((left, right) in remoteParts.zip(currentParts)) {
        val leftNumber = left.toBigIntegerOrNull()
        val rightNumber = right.toBigIntegerOrNull()
        val comparison = when {
            leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
            leftNumber != null -> -1
            rightNumber != null -> 1
            else -> left.compareTo(right)
        }
        if (comparison != 0) return comparison > 0
    }
    return remoteParts.size > currentParts.size
}

internal class AppUpdater(private val context: Context) {
    data class Release(
        val tag: String,
        val apkUrl: String?,
        val apkSize: Long = 0,
        val checksumsUrl: String? = null
    )

    fun latestRelease(): Release? = request(RELEASES_URL, "application/vnd.github+json") { response ->
        if (response.responseCode == HttpURLConnection.HTTP_NOT_FOUND) null
        else parseRelease(response.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
    }

    fun download(release: Release, onProgress: (Int?) -> Unit) = synchronized(downloadLock) {
        val url = release.apkUrl ?: throw IOException("This release has no APK")
        val apk = updateApk(context)
        val directory = requireNotNull(apk.parentFile)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create update directory")
        if (apk.exists() && !apk.delete()) throw IOException("Cannot remove previous update")
        val partial = File(directory, "pending-${apk.name}")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            request(url, "application/octet-stream") { response ->
                val total = release.apkSize.takeIf { it > 0 } ?: response.contentLengthLong
                var bytes = 0L
                var lastProgress: Int? = null
                onProgress(null)
                response.inputStream.use { input ->
                    partial.outputStream().buffered().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                            val read = input.read(buffer)
                            if (read < 0) break
                            bytes += read
                            if (total > 0 && bytes > total) throw IOException("Unexpected APK size")
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            if (total > 0) {
                                val percent = (bytes * 100 / total).toInt()
                                if (percent != lastProgress) {
                                    onProgress(percent)
                                    lastProgress = percent
                                }
                            }
                        }
                    }
                }
                if (bytes == 0L || (total > 0 && bytes != total)) throw IOException("Incomplete APK")
            }
            val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
            if (release.checksumsUrl != null) {
                val expectedSha256 = runCatching { fetchExpectedSha256(release.checksumsUrl, url) }.getOrNull()
                if (expectedSha256 != null && !expectedSha256.equals(actualSha256, ignoreCase = true)) {
                    throw IOException("APK SHA-256 checksum mismatch")
                }
            }
            verifyArchive(partial)
            if (!partial.renameTo(apk)) throw IOException("Cannot save update")
        } finally {
            partial.delete()
        }
    }

    private fun fetchExpectedSha256(checksumsUrl: String, apkUrl: String): String? {
        val apkFilename = apkUrl.substringAfterLast('/')
        return request(checksumsUrl, "text/plain") { response ->
            if (response.responseCode !in 200..299) return@request null
            val body = response.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseSha256FromSums(body, apkFilename)
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyArchive(apkFile: File) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(apkFile.path, flags)
            ?: throw IOException("Unable to parse downloaded APK")
        val archiveVersion = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        if (archive.packageName != context.packageName || archiveVersion <= BuildConfig.VERSION_CODE.toLong()) {
            throw IOException("The APK does not update this app")
        }
        val installed = pm.getPackageInfo(context.packageName, flags)
        val installedCerts = extractSignerDigests(installed)
        val archiveCerts = extractSignerDigests(archive)
        if (installedCerts.isNotEmpty() && archiveCerts.isNotEmpty() && installedCerts.intersect(archiveCerts).isEmpty()) {
            throw IOException("APK signing certificate does not match installed app")
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSignerDigests(info: android.content.pm.PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.let { si ->
                if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
            }
        } else {
            info.signatures
        } ?: return emptySet()
        return sigs.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun installSettingsIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.fromParts("package", context.packageName, null))

    fun install() {
        if (!updateApk(context).isFile) throw IOException("The downloaded update is missing")
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(ApkFileProvider.uri(context), APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    private fun <T> request(initialUrl: String, accept: String, read: (HttpURLConnection) -> T): T {
        var url = URL(initialUrl)
        repeat(6) {
            if (url.protocol != "https" || url.host.isEmpty() || url.userInfo != null) {
                throw IOException("Invalid update URL")
            }
            val response = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 20_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "SahlVoice")
            }
            try {
                val status = response.responseCode
                if (status in listOf(301, 302, 303, 307, 308)) {
                    val location = response.getHeaderField("Location") ?: throw IOException("Missing redirect URL")
                    url = URL(url, location)
                } else {
                    return read(response)
                }
            } finally {
                response.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    companion object {
        private const val RELEASES_URL = "https://api.github.com/repos/AliSherif1309/SahlVoice/releases/latest"
        internal const val APK_NAME = "SahlVoice-update.apk"
        internal const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private val downloadLock = Any()

        internal fun updateApk(context: Context) = File(context.cacheDir, "updates/$APK_NAME")

        internal fun parseSha256FromSums(sumsText: String, targetFilename: String): String? {
            for (rawLine in sumsText.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                val parts = line.split(Regex("\\s+"), limit = 2)
                if (parts.size < 2) continue
                val hash = parts[0]
                val file = parts[1].trimStart('*')
                if (hash.matches(Regex("[0-9a-fA-F]{64}")) &&
                    (file == targetFilename || file.endsWith("/$targetFilename"))
                ) {
                    return hash.lowercase()
                }
            }
            return null
        }

        internal fun parseRelease(json: String): Release {
            val payload = JSONObject(json)
            val tag = payload.getString("tag_name")
            if (!semanticVersion.matches(tag)) throw IOException("Invalid release version")
            val assets = payload.optJSONArray("assets")
            var apkUrl: String? = null
            var apkSize = 0L
            var checksumsUrl: String? = null
            for (index in 0 until (assets?.length() ?: 0)) {
                val asset = assets?.optJSONObject(index) ?: continue
                val url = asset.optString("browser_download_url")
                val name = asset.optString("name")
                val uri = runCatching { URI(url) }.getOrNull() ?: continue
                if (uri.scheme == "https" && uri.host != null && uri.userInfo == null) {
                    if (apkUrl == null && url.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = url
                        apkSize = asset.optLong("size")
                    } else if (checksumsUrl == null && name.equals("SHA256SUMS.txt", ignoreCase = true)) {
                        checksumsUrl = url
                    }
                }
            }
            return Release(tag, apkUrl, apkSize, checksumsUrl)
        }
    }
}
