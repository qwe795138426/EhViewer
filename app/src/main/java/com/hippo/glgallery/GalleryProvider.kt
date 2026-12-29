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
package com.hippo.glgallery

import androidx.annotation.CallSuper
import androidx.collection.lruCache
import com.hippo.glview.image.ImageWrapper
import com.hippo.glview.view.GLRoot
import com.hippo.image.Image
import com.hippo.util.isAtLeastO
import com.hippo.yorozuya.OSUtils
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

abstract class GalleryProvider {
    // GL idle delivery can outlive both the LRU entry and the view. Only one of
    // delivery and cancellation may take ownership of this reference.
    private class Request {
        val pending = AtomicReference<ImageWrapper?>()
        fun cancel() { pending.getAndSet(null)?.release() }
    }

    private val requests = ConcurrentHashMap<Int, Request>()
    private var stopped = false
    private val mImageCache = lruCache<Int, ImageWrapper>(
        maxSize = if (isAtLeastO) {
            (OSUtils.getTotalMemory() / 12).toInt().coerceIn(MIN_CACHE_SIZE, MAX_CACHE_SIZE)
        } else {
            (OSUtils.getAppMaxMemory() / 3 * 2).toInt()
        },
        sizeOf = { _, v -> v.cacheBytes.coerceAtMost(MAX_CACHE_SIZE + 1L).toInt() },
        onEntryRemoved = { _, _, o, _ -> o.release() },
    )

    @Volatile
    private var mListener: Listener? = null

    @Volatile
    private var mGLRoot: GLRoot? = null

    abstract suspend fun awaitReady(): Boolean

    abstract val isReady: Boolean

    abstract fun start()

    @CallSuper
    @Synchronized
    open fun stop() {
        stopped = true
        mListener = null
        mGLRoot = null
        requests.values.forEach { it.cancel() }
        requests.clear()
        trimMemory()
    }

    fun trimMemory() = mImageCache.evictAll()

    fun trimMemory(level: Int) {
        // UI_HIDDEN (20) is a lifecycle event, not a stronger RUNNING_CRITICAL (15).
        val limit = mImageCache.maxSize()
        when {
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> trimMemory()
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> mImageCache.trimToSize(limit / 2)
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> trimMemory()
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> mImageCache.trimToSize(limit / 4)
        }
    }

    fun setGLRoot(glRoot: GLRoot) {
        mGLRoot = glRoot
    }

    abstract val size: Int

    open fun bindPage(index: Int) = request(index)

    open fun onViewport(first: Int, last: Int) {}

    protected fun isCached(index: Int) = mImageCache[index] != null

    // Only query bound views during GL layout, never from a decoder thread.
    protected fun isPageLoaded(index: Int) = mListener?.isPageLoaded(index) == true

    // Called during GL layout. The texture takes ownership of this reference.
    fun acquireCachedImage(index: Int) = mImageCache[index]?.takeIf { it.obtain() }

    fun request(index: Int) {
        val request = Request()
        requests.put(index, request)?.cancel()
        acquireCachedImage(index)?.let { image ->
            dispatchImage(index, request, image)
        } ?: run {
            dispatch(index) { onPageStart(index, false) }
            onRequest(index)
        }
    }

    fun forceRequest(index: Int) {
        requests.put(index, Request())?.cancel()
        dispatch(index) { onPageStart(index, true) }
        onForceRequest(index)
    }

    fun removeCache(index: Int) {
        mImageCache.remove(index)
    }

    protected abstract fun onRequest(index: Int)

    protected abstract fun onForceRequest(index: Int)

    protected fun invalidateRequest(index: Int) {
        requests.remove(index)?.cancel()
    }

    fun cancelRequest(index: Int) {
        invalidateRequest(index)
        onCancelRequest(index)
    }

    protected abstract fun onCancelRequest(index: Int)

    fun setListener(listener: Listener?) {
        mListener = listener
    }

    fun notifyDataChanged(index: Int) {
        val listener = mListener ?: return
        val root = mGLRoot ?: return
        root.addOnGLIdleListener { _, _ ->
            if (listener === mListener && root === mGLRoot) {
                if (index < 0) listener.onDataChanged() else listener.onDataChanged(index)
            }
            false
        }
    }

    fun notifyPagePercent(index: Int, percent: Float) {
        dispatch(index) { onPagePercent(index, percent) }
    }

    @Synchronized
    fun notifyPageSucceed(index: Int, image: Image) {
        if (stopped) return image.recycle()
        val request = requests[index]
        val imageWrapper = ImageWrapper(image)
        // put() can evict even the newly inserted entry before it returns.
        val deliver = request != null && imageWrapper.obtain()
        if (imageWrapper.obtain()) mImageCache.put(index, imageWrapper)
        if (deliver) dispatchImage(index, checkNotNull(request), imageWrapper)
    }

    private fun dispatchImage(index: Int, request: Request, image: ImageWrapper) {
        val listener = mListener
        val root = mGLRoot
        request.pending.getAndSet(image)?.release()
        if (listener == null || root == null || requests[index] !== request) {
            request.cancel()
            return
        }
        root.addOnGLIdleListener { _, _ ->
            if (request.pending.compareAndSet(image, null)) {
                try {
                    if (requests[index] === request && listener === mListener && root === mGLRoot) {
                        listener.onPageSucceed(index, image)
                    }
                } finally {
                    image.release()
                }
            }
            false
        }
    }

    fun notifyPageFailed(index: Int, error: String?) {
        dispatch(index) { onPageFailed(index, error) }
    }

    // Preload callbacks can precede the first visible request. A queued event can also
    // outlive a cancellation, rebind of the same index, retry, or listener replacement.
    private inline fun dispatch(
        index: Int,
        request: Request? = requests[index],
        crossinline deliver: Listener.() -> Unit,
    ) {
        if (request == null) return
        val listener = mListener ?: return
        val glRoot = mGLRoot ?: return
        glRoot.addOnGLIdleListener { _, _ ->
            if (requests[index] === request && listener === mListener && glRoot === mGLRoot) {
                listener.deliver()
            }
            false
        }
    }

    interface Listener {
        fun isPageLoaded(index: Int): Boolean = false
        fun onDataChanged()
        fun onDataChanged(index: Int)
        fun onPageStart(index: Int, force: Boolean)
        fun onPagePercent(index: Int, percent: Float)
        fun onPageSucceed(index: Int, image: ImageWrapper)
        fun onPageFailed(index: Int, error: String?)
    }

    companion object {
        private const val MAX_CACHE_SIZE = 512 * 1024 * 1024
        private const val MIN_CACHE_SIZE = 256 * 1024 * 1024
    }
}
