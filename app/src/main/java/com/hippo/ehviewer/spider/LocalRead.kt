package com.hippo.ehviewer.spider

import androidx.annotation.MainThread
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.image.Image
import com.hippo.unifile.UniFile
import com.hippo.util.withIOContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

internal fun localSpiderInfo(dir: UniFile?, gid: Long, token: String?, rejectMismatch: Boolean = false): SpiderInfo? {
    fun matches(info: SpiderInfo) = info.gid == gid && info.token == token
    dir?.findFile(SpiderQueen.SPIDER_INFO_FILENAME)?.let(::readFromUniFile)?.let { saved ->
        if (matches(saved)) return saved
        // An imported mapping can point to a different book. Don't offer its files
        // just because the expected book also has a metadata cache entry.
        if (rejectMismatch) return null
    }
    return readFromCache(gid)?.takeIf(::matches)
}

/**
 * Tap-time check for the failed-detail action, not a list binding or an offline mode.
 * Checks only the reader's initial source. Later pages still follow normal reader policy.
 * Pass the live record, not a parcelled copy, and recheck the scene after suspension.
 * The callback runs on Main. Return true only after handing the image to the reader.
 * A stale/cancelled check must recycle even a success lost on the IO -> Main dispatch.
 */
@MainThread
internal suspend fun canStartLocalRead(
    info: DownloadInfo,
    onVerified: (Int, Image) -> Boolean = { _, _ -> false },
): Boolean {
    val gid = info.gid
    if (gid <= 0 || info.state != DownloadInfo.STATE_FINISH || DownloadManager.getDownloadInfo(gid) !== info) return false
    val token = info.token
    val dirname = DownloadManager.getDownloadDirname(gid)
    // A restored mapping must name one child of the configured download root.
    if (dirname != null && (dirname.isBlank() || dirname == "." || dirname == ".." || '/' in dirname)) return false
    ProgressFiles.await(gid)
    var decoded: Image? = null
    try {
        val page = withIOContext {
            try {
                val dir = dirname?.let { Settings.downloadLocation?.subFile(it) }?.takeIf { it.isDirectory }
                fun startPage(): Int? {
                    val saved = localSpiderInfo(dir, gid, token, rejectMismatch = true) ?: return null
                    if (saved.pages <= 0) return null
                    return saved.startPage.coerceIn(0, saved.pages - 1)
                }
                val index = startPage() ?: return@withIOContext null
                // Same decoder and cache priority as SpiderQueen. Image.decode owns the
                // source, including a snapshot kept alive by an animated drawable.
                val source = SpiderDen.localImageSource(gid, index, dir, useCache = true) ?: return@withIOContext null
                decoded = Image.decode(source)
                ensureActive()
                if (decoded == null) return@withIOContext null
                ProgressFiles.await(gid)
                index.takeIf { startPage() == it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } ?: return false
        if (DownloadManager.getDownloadInfo(gid) !== info || info.gid != gid || info.token != token ||
            info.state != DownloadInfo.STATE_FINISH || DownloadManager.getDownloadDirname(gid) != dirname ||
            !SpiderQueen.acceptsLocalStart(gid, token, page)
        ) return false
        if (onVerified(page, checkNotNull(decoded))) decoded = null
        return true
    } finally {
        decoded?.recycle()
    }
}
