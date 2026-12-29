/*
 * Copyright 2015-2016 Hippo Seven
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
package com.hippo.widget

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import androidx.annotation.DrawableRes
import androidx.annotation.IntDef
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import coil3.ImageLoader
import coil3.dispose
import coil3.imageLoader
import coil3.load
import coil3.memory.MemoryCache
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Size
import coil3.target.ImageViewTarget
import com.hippo.drawable.PreciselyClipDrawable
import com.hippo.ehviewer.R
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

open class LoadImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FixedAspectImageView(context, attrs, defStyleAttr),
    View.OnClickListener,
    View.OnLongClickListener {
    private var mOffsetX = Int.MIN_VALUE
    private var mOffsetY = Int.MIN_VALUE
    private var mClipWidth = Int.MIN_VALUE
    private var mClipHeight = Int.MIN_VALUE
    private var mKey: String? = null
    private var mUrl: String? = null
    private var mCrossfade = true
    private var mHardware = true
    private var isCover = false
    protected open val loader: ImageLoader get() = context.imageLoader
    private var coverActive = false
    private var coverReady = false
    private var coverOwner: LifecycleOwner? = null
    private var deferCover = false
    private val coverLifecycle = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = beginCover()
        override fun onStop(owner: LifecycleOwner) {
            cancelCover()
            // Briefly revisiting a page should not restart every interrupted transfer.
            deferCover = true
        }
        override fun onDestroy(owner: LifecycleOwner) = clearImage()
    }
    private var generation = 0L
    private var automaticRetry = true
    private var retryAvailable = false
    private val requestCover = Runnable {
        if (isAttachedToWindow && coverActive) reload()
    }

    fun bindCover(key: String, url: String?, flinging: Boolean = false, autoRetry: Boolean = true) {
        if (isCover && mKey == key && mUrl == url && automaticRetry == autoRetry) return
        stopCover()
        automaticRetry = autoRetry
        isCover = true
        coverReady = false
        mKey = key
        mUrl = url
        mHardware = false
        setImageDrawable(null)
        if (url.isNullOrBlank()) {
            setImageResource(R.drawable.browse_cover_missing)
        } else if (isAttachedToWindow) {
            startCover(flinging)
        }
    }

    fun startCover(flinging: Boolean) {
        if (!isCover || coverActive || mUrl.isNullOrBlank()) return
        deferCover = flinging
        val owner = findViewTreeLifecycleOwner()
        if (owner == null) {
            beginCover()
        } else if (owner !== coverOwner) {
            coverOwner?.lifecycle?.removeObserver(coverLifecycle)
            coverOwner = owner
            owner.lifecycle.addObserver(coverLifecycle)
        }
    }

    private fun beginCover() {
        if (!isCover || coverActive || mUrl.isNullOrBlank()) return
        coverActive = true
        if (coverReady && getDrawable() != null) {
            // Reattaching a ready holder bypasses Coil. Touch its LRU entry without
            // re-enqueuing or restoring images already evicted under pressure.
            mKey?.let { loader.memoryCache?.get(MemoryCache.Key(it)) }
            return
        }
        removeCallbacks(requestCover)
        retryAvailable = automaticRetry
        // Let Coil validate a cached candidate against the current size and lifecycle.
        // Do not bypass the target's generation check by installing a raw drawable here.
        val hot = deferCover && mKey?.let { loader.memoryCache?.get(MemoryCache.Key(it)) } != null
        if (deferCover && !hot) postDelayed(requestCover, 90L) else reload()
        deferCover = false
    }

    fun clearImage() {
        stopCover()
        mUrl = null
        mKey = null
        isCover = false
        coverReady = false
        setImageDrawable(null)
    }

    fun stopCover() {
        coverOwner?.lifecycle?.removeObserver(coverLifecycle)
        coverOwner = null
        cancelCover()
    }

    private fun cancelCover() {
        generation++
        coverActive = false
        removeCallbacks(requestCover)
        retryAvailable = false
        dispose()
        setRetry(false)
    }

    @RetryType
    private val mRetryType: Int =
        context.obtainStyledAttributes(attrs, R.styleable.LoadImageView, defStyleAttr, 0).run {
            getInt(R.styleable.LoadImageView_retryType, 0).also { recycle() }
        }

    private fun setRetry(canRetry: Boolean) {
        when (mRetryType) {
            RETRY_TYPE_CLICK -> {
                setOnClickListener(if (canRetry) this else null)
                isClickable = canRetry
            }
            RETRY_TYPE_LONG_CLICK -> {
                setOnLongClickListener(if (canRetry) this else null)
                isLongClickable = canRetry
            }
            RETRY_TYPE_NONE -> {}
        }
    }

    fun setClip(offsetX: Int, offsetY: Int, clipWidth: Int, clipHeight: Int) {
        mOffsetX = offsetX
        mOffsetY = offsetY
        mClipWidth = clipWidth
        mClipHeight = clipHeight
    }

    fun resetClip() {
        mOffsetX = Int.MIN_VALUE
        mOffsetY = Int.MIN_VALUE
        mClipWidth = Int.MIN_VALUE
        mClipHeight = Int.MIN_VALUE
    }

    fun load(
        key: String,
        url: String,
        crossfade: Boolean = true,
        hardware: Boolean = true,
    ) {
        mKey = key
        mUrl = url
        mCrossfade = crossfade
        mHardware = hardware
        val requestId = ++generation
        // thumb keys encode both the bound GID and URL. Coil delivers to the target
        // before calling listeners, so guard the actual write as well as the callbacks.
        fun current() = requestId == generation && key == mKey && url == mUrl
        load(url, loader) {
            if (isCover) {
                target(object : ImageViewTarget(this@LoadImageView) {
                    override var drawable: Drawable?
                        get() = super.drawable
                        set(value) {
                            if (current() && coverActive) super.drawable = value
                        }
                })
            }
            // https://coil-kt.github.io/coil/recipes/#shared-element-transitions
            allowHardware(hardware)
            placeholderMemoryCacheKey(key)
            memoryCacheKey(key)
            diskCacheKey(key)
            // Sprite previews use source-pixel offsets. Let Coil size ordinary covers to the view.
            if (mOffsetX != Int.MIN_VALUE) size(Size.ORIGINAL)
            if (!crossfade) crossfade(false) else if (isCover) crossfade(140)
            listener(
                { if (current()) setRetry(false) },
                { if (!isCover && current()) setRetry(true) },
                { _, result ->
                    if (!current()) return@listener
                    val errorDrawable = ContextCompat.getDrawable(context, R.drawable.image_failed)
                    onPreSetImageDrawable(errorDrawable, true)
                    super.setImageDrawable(errorDrawable)
                    setRetry(true)
                    val cause = result.throwable
                    if (retryAvailable && isAttachedToWindow &&
                        (cause is SocketException || cause is SocketTimeoutException || cause is UnknownHostException)
                    ) {
                        retryAvailable = false
                        postDelayed(requestCover, 1200L)
                    }
                },
                { _, result ->
                    if (current()) {
                        // Animated drawables need Coil's lifecycle target again after detach.
                        if (isCover) coverReady = result.image.shareable
                        setRetry(false)
                    }
                },
            )
        }
    }

    fun load(@DrawableRes id: Int) {
        onPreSetImageResource(id, true)
        setImageResource(id)
    }

    private fun reload() {
        removeCallbacks(requestCover)
        mKey?.let { this.load(it, mUrl!!, mCrossfade, mHardware) }
    }

    override fun setImageDrawable(drawable: Drawable?) {
        var newDrawable = drawable
        if (newDrawable != null) {
            if (Int.MIN_VALUE != mOffsetX) {
                newDrawable =
                    PreciselyClipDrawable(newDrawable, mOffsetX, mOffsetY, mClipWidth, mClipHeight)
            }
            onPreSetImageDrawable(newDrawable, true)
        }
        super.setImageDrawable(newDrawable)
    }

    override fun getDrawable(): Drawable? {
        var newDrawable = super.getDrawable()
        if (newDrawable is PreciselyClipDrawable) {
            newDrawable = newDrawable.drawable
        }
        return newDrawable
    }

    override fun onClick(v: View) {
        reload()
    }

    override fun onLongClick(v: View): Boolean {
        reload()
        return true
    }

    open fun onPreSetImageDrawable(drawable: Drawable?, isTarget: Boolean) {}

    open fun onPreSetImageResource(resId: Int, isTarget: Boolean) {}

    @IntDef(RETRY_TYPE_NONE, RETRY_TYPE_CLICK, RETRY_TYPE_LONG_CLICK)
    @Retention(AnnotationRetention.SOURCE)
    private annotation class RetryType

    companion object {
        const val RETRY_TYPE_NONE = 0
        const val RETRY_TYPE_CLICK = 1
        const val RETRY_TYPE_LONG_CLICK = 2
    }
}
