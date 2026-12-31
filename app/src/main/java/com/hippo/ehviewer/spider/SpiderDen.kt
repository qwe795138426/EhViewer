/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.spider

import android.util.Log
import com.hippo.ehviewer.EhApplication.Companion.imageCache as sCache
import com.hippo.ehviewer.EhApplication.Companion.nonCacheOkHttpClient
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhRequestBuilder
import com.hippo.ehviewer.client.EhUtils.getSuitableTitle
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.client.exception.EhException
import com.hippo.ehviewer.client.exception.QuotaExceededException
import com.hippo.ehviewer.client.getImageKey
import com.hippo.ehviewer.coil.edit
import com.hippo.ehviewer.coil.read
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.gallery.GalleryProvider2.Companion.SUPPORT_IMAGE_EXTENSIONS
import com.hippo.image.UniFileSource
import com.hippo.network.StatusCodeException
import com.hippo.unifile.TreeDocumentFile
import com.hippo.unifile.UniFile
import com.hippo.unifile.openInputStream
import com.hippo.unifile.openOutputStream
import com.hippo.unifile.sha1
import com.hippo.util.runInterruptibleOkio
import com.hippo.yorozuya.FileUtils
import com.hippo.yorozuya.cleanAsDirname
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.coroutines.executeAsync
import okio.HashingSink
import okio.buffer
import okio.sink

class SpiderDen(
    private val mGalleryInfo: GalleryInfo,
    private val imageClient: OkHttpClient = nonCacheOkHttpClient.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(Settings.downloadTimeout.coerceIn(20, 120).toLong(), TimeUnit.SECONDS)
        .build(),
) {
    private val fileHashRegex = Regex("/h/([0-9a-f]{40})")
    private val mGid = mGalleryInfo.gid

    private suspend fun <T> fetch(request: Request, consume: suspend (Response) -> T): T = coroutineScope {
        val call = imageClient.newCall(request)
        call.executeAsync().use { response ->
            // executeAsync handles cancellation until headers arrive. Also interrupt a blocked body read.
            val watch = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!this@coroutineScope.isActive) call.cancel()
                }
            }
            try {
                consume(response)
            } catch (e: IOException) {
                this@coroutineScope.ensureActive()
                throw e
            } finally {
                watch.cancel()
            }
        }
    }

    var downloadDir: UniFile? = null

    @Volatile
    @SpiderQueen.Mode
    var mode = SpiderQueen.MODE_READ
        set(value) {
            field = value
            if (field == SpiderQueen.MODE_DOWNLOAD && downloadDir == null) {
                val title = getSuitableTitle(mGalleryInfo)
                val dirname = FileUtils.sanitizeFilename("$mGid-$title")
                downloadDir = perSafeDownloadDir(mGid, dirname)
            }
        }

    private fun containInCache(index: Int): Boolean {
        val key = getImageKey(mGid, index)
        return sCache.openSnapshot(key)?.use { true } == true
    }

    private fun containInDownloadDir(index: Int): Boolean {
        val dir = downloadDir ?: return false
        return findImageFile(dir, index) != null
    }

    private fun copyFromCacheToDownloadDir(index: Int, skip: Boolean): Boolean {
        val dir = downloadDir ?: return false
        // Find image file in cache
        val key = getImageKey(mGid, index)
        return runCatching {
            sCache.read(key) {
                // Get extension
                val extension = fixExtension("." + metadata.toFile().readText())
                // Don't copy from cache if `download original image` enabled, ignore gif
                if (skip && extension != GIF_IMAGE_EXTENSION) {
                    return false
                }
                // Copy from cache to download dir
                return copyPage(UniFile.fromFile(data.toFile())!!, dir, perFilename(index, extension)) != null
            }
        }.getOrElse {
            Log.e(TAG, "Error", it)
            false
        }
    }

    fun copyFromUniFileToDownloadDir(oldDir: UniFile, oldIndex: Int, index: Int): Boolean {
        val dir = downloadDir ?: return false
        return runCatching {
            val oldFile = findImageFile(oldDir, oldIndex) ?: return false
            val extension = oldFile.name.let { name -> FileUtils.getExtensionFromFilename(name) }
            copyPage(oldFile, dir, perFilename(index, ".$extension")) != null
        }.getOrElse {
            Log.e(TAG, "Error", it)
            false
        }
    }

    // A download must never treat a read-cache entry as already saved to its destination.
    fun containsExistingImage(index: Int, @SpiderQueen.Mode mode: Int): Boolean =
        (mode == SpiderQueen.MODE_READ && containInCache(index)) || containInDownloadDir(index)

    operator fun contains(index: Int): Boolean = when (mode) {
        SpiderQueen.MODE_READ -> {
            containInCache(index) || containInDownloadDir(index)
        }
        SpiderQueen.MODE_DOWNLOAD -> {
            containInDownloadDir(index) || copyFromCacheToDownloadDir(index, Settings.skipCopyImage)
        }
        else -> {
            false
        }
    }

    private fun copyPage(source: UniFile, dir: UniFile, name: String) = saveVerified(dir, name) {
        copyBytes(source, it)
    }

    private fun copyBytes(source: UniFile, target: UniFile): Long {
        val expected = source.length()
        val copied = source.openInputStream().use { input -> target.openOutputStream().use { input.copyTo(it) } }
        checkTransferLength(expected, copied)
        return copied
    }

    // Some providers report unknown or stale metadata (notably pending MediaStore items).
    private fun UniFile.hasBytes(expected: Long): Boolean {
        if (expected <= 0) return false
        if (uri.scheme == "file") return length() == expected
        openFileDescriptor("r").use { descriptor ->
            val size = descriptor.statSize
            if (size >= 0) return size == expected
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var count = 0L
                while (count <= expected) {
                    val n = input.read(buffer)
                    if (n < 0) return count == expected
                    count += n
                }
                return false
            }
        }
    }

    private inline fun saveVerified(
        dir: UniFile,
        name: String,
        checkActive: () -> Unit = {},
        write: (UniFile) -> Long,
    ): UniFile? {
        require(name.isNotBlank() && '/' !in name && name != "." && name != "..")
        val pending = dir.createFile("${UUID.randomUUID()}.part") ?: return null
        var committed = false
        var cleaned = false
        try {
            val count = write(pending)
            if (!pending.hasBytes(count)) throw java.io.EOFException("Incomplete image file")
            checkActive()
            if (dir !is TreeDocumentFile) {
                // Same-directory rename on the local filesystem replaces atomically.
                committed = pending.renameTo(name)
            } else synchronized(treeCommitLock) {
                val old = dir.lookup(name)
                if (old != null && (!old.isFile || old.uri == pending.uri)) return null
                checkActive()
                if (old != null && !old.renameTo("$name.${UUID.randomUUID()}.bak")) return null
                try {
                    checkActive()
                    if (pending.renameTo(name)) {
                        val published = dir.lookup(name)
                        committed = published?.uri == pending.uri && published.hasBytes(count)
                    }
                } finally {
                    if (committed) {
                        old?.delete()
                    } else {
                        cleaned = true
                        pending.delete()
                        // If the provider refuses rollback, keep the uniquely named .bak.
                        old?.renameTo(name)
                    }
                }
            }
            return pending.takeIf { committed }
        } finally {
            if (!committed && !cleaned) pending.delete()
        }
    }

    @Throws(IOException::class)
    suspend fun saveImageFromUrl(
        url: String,
        referer: String?,
        dir: UniFile,
        filename: String,
    ): UniFile? {
        return fetch(EhRequestBuilder(url, referer).build()) {
            it.checkImageResponse()
            val ext = it.body.contentType()?.subtype ?: "jpg"
            val context = currentCoroutineContext()
            saveVerified(dir, "$filename.$ext", { context.ensureActive() }) { dst ->
                var ret = 0L
                runInterruptibleOkio {
                    dst.openOutputStream().sink().buffer().use { sink ->
                        it.body.source().use { source ->
                            while (true) {
                                val bytesRead = source.read(sink.buffer, 8192)
                                if (bytesRead == -1L) break
                                ret += bytesRead
                                sink.emitCompleteSegments()
                            }
                        }
                    }
                }
                checkTransferLength(it.body.contentLength(), ret)
                ret
            }
        }
    }

    @Throws(IOException::class)
    suspend fun makeHttpCallAndSaveImage(
        index: Int,
        url: String,
        referer: String?,
        onBody: () -> Unit = {},
        notifyProgress: (Long, Long, Int) -> Unit,
    ): Boolean {
        // TODO: Use HttpEngine[https://developer.android.com/reference/android/net/http/HttpEngine] directly here if available
        // Since we don't want unnecessary copy between jvm heap & native heap
        return fetch(EhRequestBuilder(url, referer).build()) {
            saveFromHttpResponse(index, it, onBody, notifyProgress)
        }
    }

    internal suspend fun saveFromHttpResponse(
        index: Int,
        response: Response,
        onBody: () -> Unit = {},
        notifyProgress: (Long, Long, Int) -> Unit,
    ): Boolean {
        response.checkImageResponse()
        onBody()
        val url = response.request.url.toString()
        val extension = response.body.contentType()?.subtype ?: "jpg"
        val length = response.body.contentLength()

        suspend fun doSave(outFile: UniFile): Long {
            var ret = 0L
            val progress = TransferProgress(length, notifyProgress)
            runInterruptibleOkio {
                val expectedHash = fileHashRegex.find(url)?.groupValues?.get(1)
                val destination = outFile.openOutputStream().sink()
                val digest = expectedHash?.let { HashingSink.sha1(destination) }
                (digest ?: destination).buffer().use { sink ->
                    response.body.source().use { source ->
                        while (true) {
                            val bytesRead = source.read(sink.buffer, 8192)
                            if (bytesRead == -1L) break
                            ret += bytesRead
                            sink.emitCompleteSegments()
                            progress.advance(bytesRead.toInt())
                        }
                    }
                }
                checkTransferLength(length, ret)
                // The incoming stream must match the site's digest. A document provider can
                // transform writes, so retain the independent read-back for non-local targets.
                if (digest != null && (digest.hash.hex() != expectedHash ||
                        outFile.uri.scheme != "file" && outFile.sha1() != expectedHash)) {
                    throw IOException("Image checksum mismatch")
                }
                progress.flush()
            }
            return ret
        }

        downloadDir?.let { dir ->
            val name = perFilename(index, fixExtension(".$extension"))
            val context = currentCoroutineContext()
            return saveVerified(dir, name, { context.ensureActive() }) { doSave(it) } != null
        }

        // Read Mode, allow save to cache
        if (mode == SpiderQueen.MODE_READ) {
            val key = getImageKey(mGid, index)
            return sCache.edit(key) {
                metadata.toFile().writeText(extension)
                doSave(UniFile.fromFile(data.toFile())!!)
            }
        }

        return false
    }

    private inline fun <T> withSource(index: Int, block: (UniFile) -> T): T? {
        sCache.read(getImageKey(mGid, index)) { return block(UniFile.fromFile(data.toFile())!!) }
        return downloadDir?.let { findImageFile(it, index) }?.let(block)
    }

    fun saveToDirectory(index: Int, dir: UniFile, name: String): UniFile? = runCatching {
        withSource(index) { copyPage(it, dir, name) }
    }.getOrNull()

    fun saveToUniFile(index: Int, file: UniFile): Boolean = runCatching {
        withSource(index) { source ->
            // A single document grant cannot rename a sibling out of the way.
            if (file.openInputStream().use { it.read() } != -1) return false
            val count = copyBytes(source, file)
            file.hasBytes(count)
        } == true
    }.getOrDefault(false)

    fun getExtension(index: Int): String? {
        val key = getImageKey(mGid, index)
        return sCache.openSnapshot(key)?.use { it.metadata.toFile().readText() }
            ?: downloadDir?.let { findImageFile(it, index) }
                ?.name.let { FileUtils.getExtensionFromFilename(it) }
    }

    fun getImageSource(index: Int): UniFileSource? =
        localImageSource(mGid, index, useCache = mode == SpiderQueen.MODE_READ, dir = downloadDir)

    // Preserve exact byte deltas for the speed estimator without posting every 8 KiB to the UI.
    private class TransferProgress(
        private val length: Long,
        private val notify: (Long, Long, Int) -> Unit,
    ) {
        private var received = 0L
        private var pending = 0
        private var lastUpdate = 0L

        fun advance(bytes: Int) {
            received += bytes
            pending += bytes
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastUpdate >= 100 || pending >= 16 * 1024 * 1024) {
                lastUpdate = now
                flush()
            }
        }

        fun flush() {
            if (pending == 0) return
            notify(length, received, pending)
            pending = 0
        }
    }

    companion object {
        private fun Response.checkImageResponse() {
            if (code == 509) throw QuotaExceededException()
            if (!isSuccessful || code == 206) throw StatusCodeException(code)
            val type = body.contentType()
            if (type != null && type.type != "image" && type.subtype != "octet-stream") {
                throw EhException(R.string.error_decoding_failed)
            }
        }

        private fun checkTransferLength(expected: Long, received: Long) {
            if (received == 0L || (expected >= 0 && received != expected)) {
                throw java.io.EOFException("Incomplete image")
            }
        }

        private val treeCommitLock = Any()
        private val TAG = SpiderDen::class.java.simpleName
        private val COMPAT_IMAGE_EXTENSIONS = SUPPORT_IMAGE_EXTENSIONS + ".jpeg"
        private val GIF_IMAGE_EXTENSION = SUPPORT_IMAGE_EXTENSIONS[2]

        /**
         * @param extension with dot
         */
        private fun fixExtension(extension: String): String = extension.takeIf { SUPPORT_IMAGE_EXTENSIONS.contains(it) }
            ?: SUPPORT_IMAGE_EXTENSIONS[0]

        internal fun localImageSource(gid: Long, index: Int, dir: UniFile?, useCache: Boolean): UniFileSource? {
            if (useCache) {
                sCache.openSnapshot(getImageKey(gid, index))?.let {
                    val source = UniFile.fromFile(it.data.toFile())!!
                    return object : UniFileSource, AutoCloseable by it {
                        override val source = source
                    }
                }
            }
            val source = findImageFile(dir ?: return null, index) ?: return null
            return object : UniFileSource {
                override val source = source
                override fun close() {}
            }
        }

        fun findImageFile(dir: UniFile, index: Int): UniFile? {
            if (dir is TreeDocumentFile && dir.needsChildListing) {
                val prefix = perFilename(index, "")
                return dir.findFirstFile(COMPAT_IMAGE_EXTENSIONS.map { prefix + it })
            }
            return COMPAT_IMAGE_EXTENSIONS.firstNotNullOfOrNull { dir.findFile(perFilename(index, it)) }
        }

        /**
         * @param extension with dot
         */
        fun perFilename(index: Int, extension: String?): String = String.format(Locale.US, "%08d%s", index + 1, extension)

        fun getGalleryDownloadDir(gid: Long): UniFile? {
            val dir = Settings.downloadLocation ?: return null
            val dirname = DownloadManager.getDownloadDirname(gid) ?: return null
            return dir.subFile(dirname)
        }

        private fun perDownloadDir(gid: Long, dirname: String): UniFile? {
            DownloadManager.putDownloadDirname(gid, dirname)
            return getGalleryDownloadDir(gid)?.takeIf { it.ensureDir() }
        }

        fun perSafeDownloadDir(gid: Long, dirname: String): UniFile? = perDownloadDir(gid, dirname) ?: perDownloadDir(gid, dirname.cleanAsDirname())
    }
}
