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
package com.hippo.ehviewer.gallery

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.SystemClock
import com.hippo.ehviewer.EhApplication.Companion.application
import com.hippo.ehviewer.GetText
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.spider.SpiderQueen
import com.hippo.ehviewer.spider.SpiderQueen.Companion.obtainSpiderQueen
import com.hippo.ehviewer.spider.SpiderQueen.Companion.releaseSpiderQueen
import com.hippo.ehviewer.spider.SpiderQueen.ReaderListener
import com.hippo.image.Image
import com.hippo.unifile.UniFile
import com.hippo.yorozuya.SimpleHandler
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

// Recheck only the two hard limits at network admission, not bandwidth or validation.
internal fun currentPreloadLimit(): Int {
    if (application.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return 0
    val connectivity = application.getSystemService(ConnectivityManager::class.java)
    return if (connectivity?.isActiveNetworkMetered != false) 1 else Int.MAX_VALUE
}

class EhGalleryProvider(private val mGalleryInfo: GalleryInfo) :
    GalleryProvider2(),
    ReaderListener {
    private lateinit var mSpiderQueen: SpiderQueen
    private val configuredCount = Settings.preloadImage.coerceIn(0, 100)
    private val smartPreload = Settings.smartPreload
    private var refreshAt = 0L
    private var limit = 0
    private var parallelPreload = false
    private val window = ReadingWindow()
    private val pending = mutableSetOf<Int>()
    private val requested = mutableSetOf<Int>()
    // A preload can stall after its only progress event, before a visible request exists.
    private val partial = mutableMapOf<Int, Float>()
    private var bindingsChanged = false

    private val preloadCount: Int
        get() {
            if (!smartPreload || configuredCount == 0) return configuredCount
            val now = SystemClock.elapsedRealtime()
            if (now >= refreshAt) {
                val budget = currentPreloadLimit()
                val network = if (budget > 1) {
                    application.getSystemService(ConnectivityManager::class.java)?.let { it.getNetworkCapabilities(it.activeNetwork) }
                } else null
                parallelPreload = network != null &&
                    network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                    network.linkDownstreamBandwidthKbps >= 10_000
                limit = minOf(budget, configuredCount)
                refreshAt = now + 2000L
            }
            return limit
        }

    internal fun setReaderVisible(visible: Boolean) {
        if (::mSpiderQueen.isInitialized) mSpiderQueen.setReaderVisible(visible)
    }

    private var localPage = -1
    private var initialViewport = false
    private val firstImage = AtomicReference<Image?>()
    internal val hasLocalStart get() = localPage >= 0

    internal fun setLocalStart(page: Int, image: Image) {
        localPage = page
        initialViewport = true
        firstImage.set(image)
    }

    override fun start() {
        mSpiderQueen = obtainSpiderQueen(mGalleryInfo, SpiderQueen.MODE_READ, hasLocalStart)
        mSpiderQueen.addOnSpiderListener(this)
    }

    override fun stop() {
        super.stop()
        firstImage.getAndSet(null)?.recycle()
        mSpiderQueen.removeOnSpiderListener(this)
        mSpiderQueen.readerStopped()
        // Keep the shared queen alive for three seconds during activity recreation.
        SimpleHandler.getInstance().postDelayed(ReleaseTask(mSpiderQueen), 3000)
    }

    override val startPage
        get() = mSpiderQueen.startPage

    override fun getImageFilename(index: Int): String = String.format(
        Locale.US,
        "%d-%s-%08d",
        mGalleryInfo.gid,
        mGalleryInfo.token,
        index + 1,
    )

    override fun getImageFilenameWithExtension(index: Int): String {
        val extension = mSpiderQueen.getExtension(index)
        if (extension != null) {
            return String.format(
                Locale.US,
                "%d-%s-%08d.%s",
                mGalleryInfo.gid,
                mGalleryInfo.token,
                index + 1,
                extension,
            )
        }
        return String.format(
            Locale.US,
            "%d-%s-%08d",
            mGalleryInfo.gid,
            mGalleryInfo.token,
            index + 1,
        )
    }

    override fun save(index: Int, file: UniFile): Boolean = mSpiderQueen.save(index, file)

    override fun save(index: Int, dir: UniFile, filename: String): UniFile? = mSpiderQueen.save(index, dir, filename)

    override suspend fun downloadOriginal(index: Int, dir: UniFile, filename: String): UniFile? = mSpiderQueen.downloadOriginal(index, dir, filename)

    override fun putStartPage(page: Int) {
        mSpiderQueen.putStartPage(page)
    }

    override val size: Int
        get() = mSpiderQueen.size

    override fun bindPage(index: Int) {
        if (isCached(index)) {
            request(index)
        } else {
            pending.add(index)
            bindingsChanged = true
        }
    }

    override fun onViewport(first: Int, last: Int) {
        if (first < 0 || last !in first until size) return
        if (!window.move(first, last) && !bindingsChanged) return
        bindingsChanged = false
        // Layout managers can keep an offscreen view bound. It must not block a new viewport.
        requested.removeAll { index ->
            if (index in first..last) return@removeAll false
            invalidateRequest(index)
            mSpiderQueen.cancelRequest(index)
            pending.add(index)
            true
        }
        for (index in first..last) {
            // A bound neighbor can still own a texture after its LRU entry was evicted.
            if (pending.remove(index) && !isPageLoaded(index)) {
                requested.add(index)
                request(index)
            }
        }
        // Do not speculatively fetch missing neighbors on the #88 landing page.
        // Visible pages still use normal reader policy; resume preloads after moving.
        if (initialViewport && localPage in first..last) return
        initialViewport = false
        val nearby = window.neighbors(size, preloadCount)
        val low = nearby.minOrNull()?.coerceAtMost(first) ?: first
        val high = nearby.maxOrNull()?.coerceAtLeast(last) ?: last
        mSpiderQueen.preloadPages(nearby.filterNot(::isCached), low to high, parallelPreload, nearby.firstOrNull())
    }

    override fun onRequest(index: Int) {
        if (index == localPage) {
            firstImage.getAndSet(null)?.let {
                notifyPageSucceed(index, it)
                return
            }
        }
        synchronized(partial) {
            partial[index]?.let { notifyPagePercent(index, it) }
        }
        mSpiderQueen.request(index)
    }

    override fun onForceRequest(index: Int) {
        synchronized(partial) { partial.remove(index) }
        mSpiderQueen.forceRequest(index)
    }

    override suspend fun awaitReady(): Boolean {
        if (!mSpiderQueen.awaitReady()) return false
        return !hasLocalStart || mSpiderQueen.acceptDecodedStart(localPage)
    }

    override val isReady: Boolean
        get() = mSpiderQueen.isReady

    override fun onCancelRequest(index: Int) {
        pending.remove(index)
        requested.remove(index)
        bindingsChanged = true
        mSpiderQueen.cancelRequest(index)
    }

    override fun onGetPages(pages: Int) {}

    override fun onGet509(index: Int) {}

    override fun onPageDownload(
        index: Int,
        contentLength: Long,
        receivedSize: Long,
        bytesRead: Int,
    ) {
        synchronized(partial) {
            val fraction = if (contentLength > 0) receivedSize.toFloat() / contentLength else -1f
            if (fraction > 0f && fraction < 1f) partial[index] = fraction else partial.remove(index)
            if (fraction >= 0f) notifyPagePercent(index, fraction)
        }
    }

    override fun onPageSuccess(index: Int, finished: Int, downloaded: Int, total: Int) {
        synchronized(partial) { partial.remove(index) }
        notifyPagePercent(index, 1f)
    }

    override fun onPageFailure(
        index: Int,
        error: String?,
        finished: Int,
        downloaded: Int,
        total: Int,
    ) {
        synchronized(partial) { partial.remove(index) }
        notifyPageFailed(index, error?.takeIf(String::isNotBlank) ?: GetText.getString(R.string.error_unknown))
    }

    override fun onFinish(finished: Int, downloaded: Int, total: Int) {}
    override fun onGetImageSuccess(index: Int, image: Image?) {
        notifyPageSucceed(index, image!!)
    }

    override fun onGetImageFailure(index: Int, error: String?) {
        notifyPageFailed(index, error ?: GetText.getString(R.string.error_decoding_failed))
    }

    private class ReleaseTask(private var mSpiderQueen: SpiderQueen?) : Runnable {
        override fun run() {
            mSpiderQueen?.let { releaseSpiderQueen(it, SpiderQueen.MODE_READ) }
            mSpiderQueen = null
        }
    }
}
