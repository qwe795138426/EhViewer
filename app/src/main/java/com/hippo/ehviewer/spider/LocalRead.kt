package com.hippo.ehviewer.spider

import androidx.annotation.MainThread
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.unifile.UniFile
import com.hippo.unifile.openInputStream
import com.hippo.util.withIOContext
import kotlinx.coroutines.CancellationException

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
 */
@MainThread
internal suspend fun canStartLocalRead(info: DownloadInfo): Boolean {
    val gid = info.gid
    if (gid <= 0 || info.state != DownloadInfo.STATE_FINISH || DownloadManager.getDownloadInfo(gid) !== info) return false
    val token = info.token
    val dirname = DownloadManager.getDownloadDirname(gid)
    // A restored mapping must name one child of the configured download root.
    if (dirname != null && (dirname.isBlank() || dirname == "." || dirname == ".." || '/' in dirname)) return false
    ProgressFiles.await(gid)
    val readable = withIOContext {
        try {
            val dir = dirname?.let { Settings.downloadLocation?.subFile(it) }?.takeIf { it.isDirectory }
            val saved = localSpiderInfo(dir, gid, token, rejectMismatch = true) ?: return@withIOContext false
            if (saved.pages <= 0) return@withIOContext false
            val index = saved.startPage.coerceIn(0, saved.pages - 1)
            SpiderDen.localImageSource(gid, index, dir, useCache = true)?.use { image ->
                image.source.openInputStream().use { it.read() != -1 }
            } == true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The storage grant or file may have disappeared since the download finished.
            false
        }
    }
    return readable && DownloadManager.getDownloadInfo(gid) === info && info.gid == gid &&
        info.token == token && info.state == DownloadInfo.STATE_FINISH && DownloadManager.getDownloadDirname(gid) == dirname
}
