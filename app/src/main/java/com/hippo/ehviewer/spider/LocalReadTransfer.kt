package com.hippo.ehviewer.spider

import androidx.annotation.MainThread
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.image.Image
import com.hippo.yorozuya.SimpleHandler
import java.util.UUID

/** One foreground handoff, never a persistent image cache or a bitmap in Binder. */
internal object LocalReadTransfer {
    const val EXTRA = "local_read_transfer"

    private class Pending(val info: DownloadInfo, val page: Int, val image: Image) {
        val id = UUID.randomUUID().toString()
        val gid = info.gid
        val token = info.token
        val directory = DownloadManager.getDownloadDirname(gid)
    }

    private var pending: Pending? = null
    private val expire = Runnable { clear() }

    private fun clear() {
        SimpleHandler.getInstance().removeCallbacks(expire)
        pending?.image?.recycle()
        pending = null
    }

    @MainThread
    fun launch(info: DownloadInfo, page: Int, image: Image, start: (String) -> Unit): Boolean {
        val next = Pending(info, page, image)
        clear()
        // startActivity and handleIntent both run on Main. Until start returns, the
        // caller still owns the image (including if the launch throws).
        start(next.id)
        pending = next
        SimpleHandler.getInstance().postDelayed(expire, 15_000L)
        return true
    }

    @MainThread
    fun take(id: String, gallery: GalleryInfo, page: Int): Image? {
        val item = pending ?: return null
        // GalleryActivity is exported. An unrelated intent cannot consume the handoff.
        if (item.id != id || item.gid != gallery.gid || item.token != gallery.token || item.page != page) return null
        if (DownloadManager.getDownloadInfo(item.gid) !== item.info || item.info.state != DownloadInfo.STATE_FINISH ||
            item.info.gid != item.gid || item.info.token != item.token || item.directory != DownloadManager.getDownloadDirname(item.gid) ||
            !SpiderQueen.acceptsLocalStart(item.gid, item.token, page)
        ) {
            clear()
            return null
        }
        SimpleHandler.getInstance().removeCallbacks(expire)
        pending = null
        return item.image
    }
}
