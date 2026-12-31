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
package com.hippo.ehviewer.ui

import android.Manifest
import android.animation.Animator
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.app.assist.AssistContent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.TextUtils
import android.util.Log
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.hippo.ehviewer.widget.ReaderOption
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hippo.app.EditTextDialogBuilder
import com.hippo.ehviewer.AppConfig
import com.hippo.ehviewer.BuildConfig
import com.hippo.ehviewer.DoublePageMode
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.spider.LocalReadTransfer
import com.hippo.ehviewer.gallery.ArchiveGalleryProvider
import com.hippo.ehviewer.gallery.EhGalleryProvider
import com.hippo.ehviewer.gallery.GalleryProvider2
import com.hippo.ehviewer.gallery.VisibleReading
import com.hippo.ehviewer.widget.GalleryGuideView
import com.hippo.ehviewer.widget.GalleryHeader
import com.hippo.ehviewer.widget.ReversibleSeekBar
import com.hippo.ehviewer.widget.SeekBarPanel
import com.hippo.glgallery.GalleryView
import com.hippo.glgallery.SimpleAdapter
import com.hippo.glview.view.GLRootView
import com.hippo.unifile.UniFile
import com.hippo.util.ExceptionUtils
import com.hippo.util.getParcelableCompat
import com.hippo.util.getParcelableExtraCompat
import com.hippo.util.isAtLeastP
import com.hippo.util.isAtLeastQ
import com.hippo.util.launchIO
import com.hippo.unifile.publishDocument
import com.hippo.util.withUIContext
import com.hippo.widget.ColorView
import com.hippo.yorozuya.AnimationUtils
import com.hippo.yorozuya.ConcurrentPool
import com.hippo.yorozuya.FileUtils
import com.hippo.yorozuya.LayoutUtils
import com.hippo.yorozuya.MathUtils
import com.hippo.yorozuya.ResourcesUtils
import com.hippo.yorozuya.SimpleAnimatorListener
import com.hippo.yorozuya.SimpleHandler
import com.hippo.yorozuya.ViewUtils
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import rikka.core.res.isNight
import rikka.core.res.resolveColor

class GalleryActivity :
    EhActivity(),
    OnSeekBarChangeListener {
    private val requestStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { result ->
        if (result && mSavingPage != -1) {
            saveImage(mSavingPage)
        } else {
            Toast.makeText(this, R.string.error_cant_save_image, Toast.LENGTH_SHORT).show()
        }
        mSavingPage = -1
    }
    private val saveImageToLauncher = registerForActivityResult(
        CreateDocument("application/octet-stream"),
    ) { uri ->
        val name = mCacheFileName ?: return@registerForActivityResult
        mCacheFileName = null
        val dir = AppConfig.getExternalTempDir() ?: return@registerForActivityResult
        val cacheFile = File(dir, name)
        lifecycleScope.launchIO {
            val saved = try {
                if (uri == null) return@launchIO
                publishDocument(this@GalleryActivity, uri, cacheFile)
                true
            } catch (e: Exception) {
                Log.e(TAG, "Image export failed: ${e.javaClass.simpleName}")
                false
            } finally {
                cacheFile.delete()
            }
            withUIContext {
                val message = if (saved) getString(R.string.image_saved, uri?.path) else getString(R.string.error_cant_save_image)
                Toast.makeText(this@GalleryActivity, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
    private val mHideSliderRunnable = Runnable {
        mSeekBarPanel?.let { hideSlider(it) }
    }
    private val mHideSliderListener: SimpleAnimatorListener = object : SimpleAnimatorListener() {
        override fun onAnimationEnd(animation: Animator) {
            mSeekBarPanelAnimator = null
            mSeekBarPanel?.visibility = View.INVISIBLE
        }
    }
    private val mShowSliderListener: SimpleAnimatorListener = object : SimpleAnimatorListener() {
        override fun onAnimationEnd(animation: Animator) {
            mSeekBarPanelAnimator = null
        }
    }
    private val mNotifyTaskPool = ConcurrentPool<NotifyTask>(3)
    private var mAction: String? = null
    private var mFilename: String? = null
    private var mUri: Uri? = null
    private var mGalleryInfo: GalleryInfo? = null
    private var mPage = 0
    private var mCacheFileName: String? = null
    private var mGLRootView: GLRootView? = null
    private var mGalleryView: GalleryView? = null
    private var mGalleryProvider: GalleryProvider2? = null
    private var mGalleryAdapter: GalleryAdapter? = null
    private var insetsController: WindowInsetsControllerCompat? = null
    private var mMaskView: ColorView? = null
    private var mClock: View? = null
    private var mProgress: TextView? = null
    private var mBattery: View? = null
    private var mSeekBarPanel: SeekBarPanel? = null
    private var mGLLoading: View? = null
    private var mLeftText: TextView? = null
    private var mRightText: TextView? = null
    private var mSeekBar: ReversibleSeekBar? = null
    private var mAutoTransfer: ImageView? = null
    private var mSeekBarPanelAnimator: ObjectAnimator? = null
    private var mLayoutMode = 0
    private var mSize = 0
    private var jumpOrigin = -1
    private var mCurrentIndex = -1
    private var mCurrentEndIndex = 0
    private var mTrackingSeekBar = false
    private var mSavingPage = -1
    private lateinit var builder: EditTextDialogBuilder
    private lateinit var dialog: AlertDialog
    private var dialogShown = false
    private var mAutoTransferJob: Job? = null
    private var mTurnPageIntervalVal = Settings.turnPageInterval

    private val galleryDetailUrl: String?
        get() {
            val gid: Long
            val token: String
            if (mGalleryInfo != null) {
                gid = mGalleryInfo!!.gid
                token = mGalleryInfo!!.token!!
            } else {
                return null
            }
            return EhUrl.getGalleryDetailUrl(gid, token, 0, false)
        }

    private fun buildProvider(replace: Boolean = false, localKey: String? = null) {
        setOrientation()
        if (mGalleryProvider != null) {
            if (!replace) return
            releaseGallery()
        }
        if (ACTION_EH == mAction) {
            mGalleryInfo?.let { info ->
                val provider = EhGalleryProvider(info)
                if (localKey != null) {
                    val image = LocalReadTransfer.take(localKey, info, mPage)
                    if (image == null) {
                        Toast.makeText(this, R.string.local_read_unavailable, Toast.LENGTH_LONG).show()
                        return
                    }
                    provider.setLocalStart(mPage, image)
                }
                mGalleryProvider = provider
            }
        } else if (Intent.ACTION_VIEW == mAction) {
            if (mUri != null) {
                try {
                    grantUriPermission(
                        BuildConfig.APPLICATION_ID,
                        mUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                } catch (_: Exception) {
                    Toast.makeText(this, R.string.error_reading_failed, Toast.LENGTH_SHORT).show()
                }
                val continuation: AtomicReference<Continuation<String>?> = AtomicReference(null)
                mGalleryProvider = ArchiveGalleryProvider(
                    this,
                    mUri!!,
                    flow {
                        if (!dialogShown) {
                            withUIContext {
                                dialogShown = true
                                dialog.run {
                                    show()
                                    getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                                        val passwd = builder.text
                                        if (passwd.isEmpty()) {
                                            builder.setError(getString(R.string.passwd_cannot_be_empty))
                                        } else {
                                            continuation.getAndSet(null)?.resume(passwd)
                                        }
                                    }
                                    setOnCancelListener {
                                        finish()
                                    }
                                }
                            }
                        }
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val r = suspendCancellableCoroutine {
                                continuation.set(it)
                                it.invokeOnCancellation { dialog.dismiss() }
                            }
                            emit(r)
                            withUIContext {
                                builder.setError(getString(R.string.passwd_wrong))
                            }
                        }
                    },
                )
            }
        }
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        mAction = intent.action
        mFilename = intent.getStringExtra(KEY_FILENAME)
        mUri = intent.data
        mGalleryInfo = intent.getParcelableExtraCompat(KEY_GALLERY_INFO)
        mPage = intent.getIntExtra(KEY_PAGE, -1)
    }

    private fun onInit() {
        handleIntent(intent)
        buildProvider(localKey = intent?.getStringExtra(LocalReadTransfer.EXTRA))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        mSeekBar?.cancelTracking()
        saveReadingMark()
        stopAutoTransfer()
        jumpOrigin = -1
        handleIntent(intent)
        mCurrentIndex = -1
        buildProvider(true, intent.getStringExtra(LocalReadTransfer.EXTRA))
        mGalleryProvider?.let(::startProvider) ?: finish()
    }

    private fun startProvider(provider: GalleryProvider2) {
        provider.start()
        // onNewIntent can reuse a Queen without another onStart or onStop.
        if (provider is EhGalleryProvider) {
            provider.setReaderVisible(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        }
        lifecycleScope.launchIO {
            val ready = provider.awaitReady()
            withUIContext {
                if (mGalleryProvider !== provider) return@withUIContext
                if (ready) {
                    setGallery()
                } else if (provider is EhGalleryProvider) {
                    releaseGallery()
                    if (!isFinishing) {
                        val message = if (provider.hasLocalStart) R.string.local_read_unavailable else R.string.error_reading_failed
                        Toast.makeText(this@GalleryActivity, message, Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
            }
        }
    }

    private fun onRestore(savedInstanceState: Bundle) {
        mCacheFileName = savedInstanceState.getString("pendingImageFile")
        mAction = savedInstanceState.getString(KEY_ACTION)
        mFilename = savedInstanceState.getString(KEY_FILENAME)
        mUri = savedInstanceState.getParcelableCompat(KEY_URI)
        mGalleryInfo = savedInstanceState.getParcelableCompat(KEY_GALLERY_INFO)
        mPage = savedInstanceState.getInt(KEY_PAGE, -1)
        jumpOrigin = savedInstanceState.getInt(KEY_JUMP_ORIGIN, -1)
        mCurrentIndex = savedInstanceState.getInt(KEY_CURRENT_INDEX, -1)
        buildProvider()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pendingImageFile", mCacheFileName)
        outState.putString(KEY_ACTION, mAction)
        outState.putString(KEY_FILENAME, mFilename)
        outState.putParcelable(KEY_URI, mUri)
        if (mGalleryInfo != null) {
            outState.putParcelable(KEY_GALLERY_INFO, mGalleryInfo)
        }
        outState.putInt(KEY_PAGE, mPage)
        outState.putInt(KEY_JUMP_ORIGIN, jumpOrigin)
        outState.putInt(KEY_CURRENT_INDEX, mCurrentIndex)
    }

    override fun attachBaseContext(newBase: Context) {
        delegate.localNightMode = when (Settings.readTheme) {
            1 -> AppCompatDelegate.MODE_NIGHT_YES
            2 -> AppCompatDelegate.MODE_NIGHT_NO
            else -> Settings.theme
        }
        super.attachBaseContext(newBase)
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        if (Settings.readingFullscreen) {
            window.addFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
        }
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            onInit()
        } else {
            onRestore(savedInstanceState)
        }
        builder = EditTextDialogBuilder(this, null, getString(R.string.archive_passwd))
        builder.setTitle(getString(R.string.archive_need_passwd))
        builder.setPositiveButton(getString(android.R.string.ok), null)
        dialog = builder.create()
        dialog.setCanceledOnTouchOutside(false)

        mGalleryProvider.let {
            if (it == null) {
                finish()
                return
            }
            initializeGallery()
            startProvider(it)
        }
    }

    private fun initializeGallery() {
        setContentView(R.layout.activity_gallery)
        mGLRootView = ViewUtils.`$$`(this, R.id.gl_root_view) as GLRootView
        mMaskView = ViewUtils.`$$`(this, R.id.mask) as ColorView
        mClock = ViewUtils.`$$`(this, R.id.clock)
        mProgress = ViewUtils.`$$`(this, R.id.progress) as TextView
        mBattery = ViewUtils.`$$`(this, R.id.battery)
        mSeekBarPanel = findViewById(R.id.seek_bar_panel)
        mGLLoading = ViewUtils.`$$`(this, R.id.gl_loading)
        mLeftText = ViewUtils.`$$`(mSeekBarPanel, R.id.left) as TextView
        mRightText = ViewUtils.`$$`(mSeekBarPanel, R.id.right) as TextView
        mSeekBar = ViewUtils.`$$`(mSeekBarPanel, R.id.seek_bar) as ReversibleSeekBar
        mAutoTransfer = ViewUtils.`$$`(mSeekBarPanel, R.id.auto_transfer) as ImageView
        mClock!!.visibility = if (Settings.showClock) View.VISIBLE else View.GONE
        mProgress!!.visibility = if (Settings.showProgress) View.VISIBLE else View.GONE
        mBattery!!.visibility = if (Settings.showBattery) View.VISIBLE else View.GONE
        mMaskView!!.setOnGenericMotionListener { _: View?, event: MotionEvent ->
            if (mGalleryView == null) {
                return@setOnGenericMotionListener false
            }
            if (event.action == MotionEvent.ACTION_SCROLL) {
                val scroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 300
                val isNext = scroll < 0.0f

                when (mLayoutMode) {
                    GalleryView.LAYOUT_RIGHT_TO_LEFT -> {
                        mGalleryView?.run { if (isNext) pageLeft() else pageRight() }
                    }
                    GalleryView.LAYOUT_LEFT_TO_RIGHT -> {
                        mGalleryView?.run { if (isNext) pageRight() else pageLeft() }
                    }
                    GalleryView.LAYOUT_TOP_TO_BOTTOM -> {
                        mGalleryView?.onScroll(0f, -scroll, 0f, -scroll, 0f, -scroll)
                    }
                }
            }
            false
        }
        mSeekBar!!.setOnSeekBarChangeListener(this)
        mLeftText!!.setOnClickListener { showPageJump() }
        mRightText!!.setOnClickListener { showPageJump() }
        findViewById<View>(R.id.reader_jump).setOnClickListener { showPageJump() }
        findViewById<View>(R.id.reader_return).setOnClickListener { jumpTo(jumpOrigin) }
        findViewById<View>(R.id.reader_tools).setOnClickListener { onTapMenuArea() }
        for (id in listOf(R.id.reader_jump, R.id.reader_tools, R.id.auto_transfer)) {
            val button = findViewById<View>(id)
            androidx.appcompat.widget.TooltipCompat.setTooltipText(button, button.contentDescription)
        }
        mAutoTransfer!!.setOnClickListener { autoTransfer() }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        insetsController = WindowCompat.getInsetsController(window, window.decorView)
        if (Settings.readingFullscreen) {
            insetsController!!.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController!!.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            insetsController!!.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            insetsController!!.show(WindowInsetsCompat.Type.systemBars())
        }
        val night = resources.configuration.isNight()
        insetsController!!.isAppearanceLightStatusBars = !night

        // Cutout
        if (isAtLeastP) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val galleryHeader = findViewById<GalleryHeader>(R.id.gallery_header)
        ViewCompat.setOnApplyWindowInsetsListener(galleryHeader) { _: View?, insets: WindowInsetsCompat ->
            // Fullscreen readers temporarily reveal system bars together with the slider.
            val statusTop = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            galleryHeader.setTopInsets(statusTop)
            galleryHeader.setDisplayCutout(insets.displayCutout)
            insets
        }

        // Screen lightness
        setScreenLightness(Settings.customScreenLightness, Settings.screenLightness)

        // Update keep screen on
        if (Settings.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        // Guide
        if (Settings.guideGallery) {
            val mainLayout = ViewUtils.`$$`(this, R.id.main) as FrameLayout
            mainLayout.addView(GalleryGuideView(this))
        }
    }

    private fun setGallery() {
        if (mGalleryProvider?.isReady != true) return

        // TODO: Not well place to call it
        dialog.dismiss()

        mGLLoading?.visibility = View.GONE
        mGLRootView?.visibility = View.VISIBLE
        // Get start page
        val provider = mGalleryProvider ?: return
        mCurrentIndex = initialPage(mCurrentIndex, mPage, provider.startPage, provider.size)
        mCurrentEndIndex = mCurrentIndex
        mGalleryAdapter = GalleryAdapter(mGLRootView!!, provider)
        val resources = resources
        mGalleryView = GalleryView.Builder(this, mGalleryAdapter!!)
            .setListener(ReaderListener(provider))
            .setLayoutMode(Settings.readingDirection)
            .setDoublePageEnabled(DoublePageMode.isEnabled(Settings.doublePageMode, resources.configuration.orientation))
            .setDoublePageOffset(Settings.doublePageOffset)
            .setScaleMode(Settings.pageScaling)
            .setStartPosition(Settings.startPosition)
            .setStartPage(mCurrentIndex)
            .setBackgroundColor(theme.resolveColor(android.R.attr.colorBackground))
            .setPagerInterval(LayoutUtils.dp2pix(this, Settings.pageInterval.toFloat()))
            .setScrollInterval(LayoutUtils.dp2pix(this, Settings.pageInterval.toFloat()))
            .setPageMinHeight(resources.getDimensionPixelOffset(R.dimen.gallery_page_min_height))
            .setPageInfoInterval(resources.getDimensionPixelOffset(R.dimen.gallery_page_info_interval))
            .setProgressColor(ResourcesUtils.getAttrColor(this, androidx.appcompat.R.attr.colorPrimary))
            .setProgressSize(resources.getDimensionPixelOffset(R.dimen.gallery_progress_size))
            .setPageTextColor(theme.resolveColor(android.R.attr.textColorSecondary))
            .setPageTextSize(resources.getDimensionPixelOffset(R.dimen.gallery_page_text_size))
            .setPageTextTypeface(Typeface.DEFAULT)
            .setErrorTextColor(this@GalleryActivity.getColor(R.color.red_500))
            .setErrorTextSize(resources.getDimensionPixelOffset(R.dimen.gallery_error_text_size))
            .setEmptyString(resources.getString(R.string.error_empty))
            .build()
        mGalleryView!!.setOneHandTaps(Settings.oneHandTaps)
        mGalleryProvider!!.setListener(mGalleryAdapter)
        mGalleryProvider!!.setGLRoot(mGLRootView!!)
        mGLRootView!!.setContentPane(mGalleryView)
        if (mGalleryView != null) {
            mLayoutMode = mGalleryView!!.layoutMode
        }
        mSize = mGalleryProvider!!.size
        updateSlider()
    }

    private fun setOrientation() {
        val targetOrientation = when (Settings.screenRotation) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            3 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (requestedOrientation != targetOrientation) {
            requestedOrientation = targetOrientation
        }
    }

    private fun pageTurn(isPrevious: Boolean) {
        val isRTL = mLayoutMode == GalleryView.LAYOUT_RIGHT_TO_LEFT
        if (isPrevious xor isRTL) {
            mGalleryView?.pageLeft()
        } else {
            mGalleryView?.pageRight()
        }
    }

    private fun autoTransfer() {
        if (mAutoTransferJob == null && mCurrentEndIndex + 1 < mSize) {
            startAutoTransfer()
        } else {
            stopAutoTransfer()
        }
    }

    private fun startAutoTransfer() {
        mAutoTransfer?.setImageResource(R.drawable.v_pause_x24)
        mAutoTransfer?.contentDescription = getString(R.string.reader_pause)
        mAutoTransfer?.let { androidx.appcompat.widget.TooltipCompat.setTooltipText(it, it.contentDescription) }
        mAutoTransferJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(mTurnPageIntervalVal.coerceAtLeast(1) * 1000L)
                    if (!mTrackingSeekBar) pageTurn(false)
                }
            }
        }
    }

    private fun stopAutoTransfer() {
        mAutoTransfer?.setImageResource(R.drawable.v_play_x24)
        mAutoTransfer?.contentDescription = getString(R.string.reader_play)
        mAutoTransfer?.let { androidx.appcompat.widget.TooltipCompat.setTooltipText(it, it.contentDescription) }
        mAutoTransferJob?.cancel()
        mAutoTransferJob = null
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        mGalleryProvider?.trimMemory(level)
    }

    private fun releaseGallery() {
        mGalleryProvider?.setListener(null)
        // Detaching unbinds all pages and releases texture references before closing the source.
        mGLRootView?.let { root ->
            root.lockRenderThread()
            try {
                root.setContentPane(null)
                mGalleryAdapter?.clearUploader()
            } finally {
                root.unlockRenderThread()
            }
        }
        mGalleryView = null
        mGalleryAdapter = null
        mGalleryProvider?.stop()
        mGalleryProvider = null
    }

    override fun onDestroy() {
        super.onDestroy()
        mAutoTransferJob?.cancel()
        releaseGallery()
        mGLRootView = null
        mMaskView = null
        mClock = null
        mProgress = null
        mBattery = null
        mSeekBarPanel = null
        mGLLoading = null
        mLeftText = null
        mRightText = null
        mSeekBar = null
        mAutoTransfer = null
        mAutoTransferJob = null
        SimpleHandler.getInstance().removeCallbacks(mHideSliderRunnable)
    }

    private fun saveReadingMark() {
        val info = mGalleryInfo ?: return
        if (mAction != ACTION_EH) return
        val adapter = mGalleryAdapter ?: return
        if (adapter.galleryId != info.gid) return
        val page = adapter.reading.takePage() ?: return
        val total = adapter.size()
        if (page !in 1..total) return
        EhDB.history.save(info, page, total)
    }

    // Paused activities can still be visible (split screen, dialogs).
    override fun onStart() {
        super.onStart()
        (mGalleryProvider as? EhGalleryProvider)?.setReaderVisible(true)
    }

    override fun onStop() {
        (mGalleryProvider as? EhGalleryProvider)?.setReaderVisible(false)
        super.onStop()
    }

    override fun onPause() {
        mSeekBar?.cancelTracking()
        super.onPause()
        mGLRootView?.onPause()
        saveReadingMark()
    }

    override fun onResume() {
        super.onResume()
        mGLRootView?.onResume()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mSeekBar?.cancelTracking()
        mGalleryView?.setDoublePageEnabled(DoublePageMode.isEnabled(Settings.doublePageMode, newConfig.orientation))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        mGalleryView ?: return super.onKeyDown(keyCode, event)

        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (!Settings.volumePage) {
                    false
                } else {
                    val isPrevious = Settings.reverseVolumePage.xor(keyCode == KeyEvent.KEYCODE_VOLUME_UP)
                    val shouldTurn = event.repeatCount % (Settings.volumePageInterval + 1) == 0

                    if (shouldTurn) pageTurn(isPrevious)
                    true
                }
            }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_UP -> pageTurn(true).let { true }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_DOWN -> pageTurn(false).let { true }
            KeyEvent.KEYCODE_DPAD_LEFT -> mGalleryView!!.pageLeft().let { true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> mGalleryView!!.pageRight().let { true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MENU -> {
                onTapMenuArea()
                true
            }
            else -> false
        } ||
            super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        // Check volume
        if (Settings.volumePage) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                keyCode == KeyEvent.KEYCODE_VOLUME_UP
            ) {
                return true
            }
        }

        // Check keyboard and Dpad
        return if (keyCode == KeyEvent.KEYCODE_PAGE_UP ||
            keyCode == KeyEvent.KEYCODE_PAGE_DOWN ||
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
            keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_SPACE ||
            keyCode == KeyEvent.KEYCODE_MENU
        ) {
            true
        } else {
            super.onKeyUp(keyCode, event)
        }
    }

    @SuppressLint("SetTextI18n")
    private fun updateProgress() {
        if (mSize > 0 && mCurrentEndIndex + 1 >= mSize && mAutoTransferJob != null) {
            stopAutoTransfer()
        }
        mProgress?.text = if (mSize <= 0 || mCurrentIndex < 0) {
            null
        } else if (mCurrentEndIndex > mCurrentIndex && mCurrentEndIndex < mSize) {
            val first = if (mLayoutMode == GalleryView.LAYOUT_RIGHT_TO_LEFT) mCurrentEndIndex else mCurrentIndex
            val last = if (mLayoutMode == GalleryView.LAYOUT_RIGHT_TO_LEFT) mCurrentIndex else mCurrentEndIndex
            "${first + 1}-${last + 1}/$mSize"
        } else {
            "${mCurrentIndex + 1}/$mSize"
        }
    }

    private fun jumpTo(index: Int) {
        val gallery = mGalleryView ?: return
        if (index !in 0 until mSize || index == mCurrentIndex) return
        if (mAutoTransferJob != null) stopAutoTransfer()
        jumpOrigin = mCurrentIndex
        gallery.setCurrentPage(index)
    }

    private fun showPageJump() {
        if (mSize <= 0 || mCurrentIndex < 0) return
        val hint = getString(R.string.go_to_hint, mCurrentIndex + 1, mSize)
        val input = EditTextDialogBuilder(this, null, hint)
        input.editText.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        val origin = jumpOrigin
        if (origin in 0 until mSize && origin != mCurrentIndex) {
            input.setNeutralButton(getString(R.string.return_to_page, origin + 1)) { _, _ -> jumpTo(origin) }
        }
        val prompt = input.setTitle(R.string.go_to)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        prompt.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val page = input.text.trim().toIntOrNull()
            if (page == null || page !in 1..mSize) {
                input.editText.error = "1…$mSize"
                return@setOnClickListener
            }
            jumpTo(page - 1)
            prompt.dismiss()
        }
    }

    @SuppressLint("SetTextI18n")
    private fun updateSlider() {
        if (mSeekBar == null || mRightText == null || mLeftText == null || mCurrentIndex !in 0 until mSize) {
            return
        }
        val start: TextView
        val end: TextView
        if (mLayoutMode == GalleryView.LAYOUT_RIGHT_TO_LEFT) {
            start = mRightText!!
            end = mLeftText!!
            mSeekBar!!.setReverse(true)
        } else {
            start = mLeftText!!
            end = mRightText!!
            mSeekBar!!.setReverse(false)
        }
        mSeekBar!!.max = mSize - 1
        // Keep the track width stable when the target crosses a page-number digit boundary.
        start.text = (mCurrentIndex + 1).toString()
        if (mTrackingSeekBar) {
            mSeekBarPanel?.showPreview(mSeekBar!!.progress, mCurrentIndex, mSize)
        } else {
            mSeekBar!!.progress = mCurrentIndex
        }
        end.text = mSize.toString()
        mSeekBarPanel?.findViewById<TextView>(R.id.reader_return)?.apply {
            val canReturn = jumpOrigin in 0 until mSize && jumpOrigin != mCurrentIndex
            isClickable = canReturn
            isFocusable = canReturn
            text = if (canReturn) {
                getString(R.string.return_to_page, jumpOrigin + 1)
            } else {
                "${(mCurrentEndIndex.coerceIn(mCurrentIndex, mSize - 1) + 1) * 100L / mSize}%"
            }
        }
        val canPlay = mCurrentEndIndex + 1 < mSize
        mAutoTransfer?.isEnabled = canPlay
        mAutoTransfer?.alpha = if (canPlay) 1f else 0.4f
    }

    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
        if (!fromUser) return
        if (mTrackingSeekBar) {
            mSeekBarPanel?.showPreview(progress, mCurrentIndex, mSize)
        } else {
            // Keyboard and accessibility actions don't start a touch gesture.
            jumpTo(progress)
        }
    }

    override fun onStartTrackingTouch(seekBar: SeekBar) {
        mTrackingSeekBar = true
        mSeekBarPanel?.showPreview(seekBar.progress, mCurrentIndex, mSize)
        SimpleHandler.getInstance().removeCallbacks(mHideSliderRunnable)
    }

    override fun onStopTrackingTouch(seekBar: SeekBar) {
        if (!mTrackingSeekBar) return
        mTrackingSeekBar = false
        mSeekBarPanel?.hidePreview()
        if (mSeekBar?.isCanceling == true) updateSlider() else jumpTo(seekBar.progress)
        SimpleHandler.getInstance().postDelayed(mHideSliderRunnable, HIDE_SLIDER_DELAY)
    }

    internal fun onTapSliderArea() {
        mGalleryProvider?.let { ReaderListener(it).onTapSliderArea() }
    }

    private fun onTapMenuArea() {
        val task = mNotifyTaskPool.pop() ?: NotifyTask()
        task.setData(NOTIFY_KEY_TAP_MENU_AREA, 0)
        SimpleHandler.getInstance().post(task)
    }

    private inner class ReaderListener(private val provider: GalleryProvider2) : GalleryView.Listener {
        private fun post(key: Int, value: Int = 0, end: Int = value) {
            val task = mNotifyTaskPool.pop() ?: NotifyTask()
            task.setData(key, value, end, provider)
            SimpleHandler.getInstance().post(task)
        }

        override fun onUpdateCurrentIndex(index: Int, endIndex: Int) = post(NOTIFY_KEY_CURRENT_INDEX, index, endIndex)
        override fun onTapSliderArea() = post(NOTIFY_KEY_TAP_SLIDER_AREA)
        override fun onTapMenuArea() = post(NOTIFY_KEY_TAP_MENU_AREA)
        override fun onTapErrorText(index: Int) = post(NOTIFY_KEY_TAP_ERROR_TEXT, index)
        override fun onLongPressPage(index: Int) = post(NOTIFY_KEY_LONG_PRESS_PAGE, index)
    }

    private fun showSlider(sliderPanel: View) {
        if (null != mSeekBarPanelAnimator) {
            mSeekBarPanelAnimator!!.cancel()
            mSeekBarPanelAnimator = null
        }
        sliderPanel.translationY = sliderPanel.height.toFloat()
        sliderPanel.visibility = View.VISIBLE
        mSeekBarPanelAnimator = ObjectAnimator.ofFloat(sliderPanel, "translationY", 0.0f)
        mSeekBarPanelAnimator!!.duration = SLIDER_ANIMATION_DURING
        mSeekBarPanelAnimator!!.interpolator = AnimationUtils.FAST_SLOW_INTERPOLATOR
        mSeekBarPanelAnimator!!.addListener(mShowSliderListener)
        mSeekBarPanelAnimator!!.start()
        if (Settings.readingFullscreen) insetsController?.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun hideSlider(sliderPanel: View) {
        mSeekBar?.cancelTracking()
        SimpleHandler.getInstance().removeCallbacks(mHideSliderRunnable)
        if (null != mSeekBarPanelAnimator) {
            mSeekBarPanelAnimator!!.cancel()
            mSeekBarPanelAnimator = null
        }
        mSeekBarPanelAnimator =
            ObjectAnimator.ofFloat(sliderPanel, "translationY", sliderPanel.height.toFloat())
        mSeekBarPanelAnimator!!.duration = SLIDER_ANIMATION_DURING
        mSeekBarPanelAnimator!!.interpolator = AnimationUtils.SLOW_FAST_INTERPOLATOR
        mSeekBarPanelAnimator!!.addListener(mHideSliderListener)
        mSeekBarPanelAnimator!!.start()
        if (Settings.readingFullscreen) insetsController?.hide(WindowInsetsCompat.Type.systemBars())
    }

    /**
     * @param lightness 0 - 200
     */
    private fun setScreenLightness(enable: Boolean, lightness: Int) {
        var mLightness = lightness
        if (null == mMaskView) {
            return
        }
        val w = window
        val lp = w.attributes
        if (enable) {
            mLightness = MathUtils.clamp(mLightness, 0, 200)
            if (mLightness > 100) {
                mMaskView!!.setColor(0)
                // Avoid BRIGHTNESS_OVERRIDE_OFF,
                // screen may be off when lp.screenBrightness is 0.0f
                lp.screenBrightness = ((mLightness - 100) / 100.0f).coerceAtLeast(0.01f)
            } else {
                mMaskView!!.setColor(MathUtils.lerp(0xde, 0x00, mLightness / 100.0f) shl 24)
                lp.screenBrightness = 0.01f
            }
        } else {
            mMaskView!!.setColor(0)
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        w.attributes = lp
    }

    private fun shareImage(page: Int) {
        if (null == mGalleryProvider) {
            return
        }
        val dir = AppConfig.getExternalTempDir()
        if (null == dir) {
            Toast.makeText(this, R.string.error_cant_create_temp_file, Toast.LENGTH_SHORT).show()
            return
        }
        val file = mGalleryProvider!!.save(
            page,
            UniFile.fromFile(dir)!!,
            mGalleryProvider!!.getImageFilename(page),
        )
        if (file == null) {
            Toast.makeText(this, R.string.error_cant_save_image, Toast.LENGTH_SHORT).show()
            return
        }
        val filename = file.name
        if (filename == null) {
            Toast.makeText(this, R.string.error_cant_save_image, Toast.LENGTH_SHORT).show()
            return
        }
        var mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
            MimeTypeMap.getFileExtensionFromUrl(filename),
        )
        if (TextUtils.isEmpty(mimeType)) {
            mimeType = "image/jpeg"
        }
        val uri = FileProvider.getUriForFile(
            this,
            BuildConfig.APPLICATION_ID + ".fileprovider",
            File(dir, filename),
        )
        val intent = Intent()
        intent.action = Intent.ACTION_SEND
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.putExtra(Intent.EXTRA_STREAM, uri)
        if (mGalleryInfo != null) {
            intent.putExtra(
                Intent.EXTRA_TEXT,
                EhUrl.getGalleryDetailUrl(mGalleryInfo!!.gid, mGalleryInfo!!.token),
            )
        }
        intent.setDataAndType(uri, mimeType)
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.share_image)))
        } catch (e: Throwable) {
            ExceptionUtils.throwIfFatal(e)
            Toast.makeText(this, R.string.error_cant_find_activity, Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyImage(page: Int) {
        if (null == mGalleryProvider) {
            return
        }
        val dir = AppConfig.getExternalCopyTempDir()
        if (null == dir) {
            Toast.makeText(this, R.string.error_cant_create_temp_file, Toast.LENGTH_SHORT).show()
            return
        }
        val file = mGalleryProvider!!.save(
            page,
            UniFile.fromFile(dir)!!,
            mGalleryProvider!!.getImageFilename(page),
        )
        if (file == null) {
            Toast.makeText(this, R.string.error_cant_save_image, Toast.LENGTH_SHORT).show()
            return
        }
        val filename = file.name
        if (filename == null) {
            Toast.makeText(this, R.string.error_cant_save_image, Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(
            this,
            BuildConfig.APPLICATION_ID + ".fileprovider",
            File(dir, filename),
        )
        val clipboardManager = getSystemService(ClipboardManager::class.java)
        if (clipboardManager != null) {
            val clipData = ClipData.newUri(contentResolver, "ehviewer", uri)
            clipboardManager.setPrimaryClip(clipData)
            Toast.makeText(this, getString(R.string.copied_to_clipboard), Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveImage(page: Int) {
        if (null == mGalleryProvider) {
            return
        }
        if (!isAtLeastQ &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            mSavingPage = page
            requestStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val filename = mGalleryProvider!!.getImageFilenameWithExtension(page)
        var mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
            MimeTypeMap.getFileExtensionFromUrl(filename),
        )
        if (TextUtils.isEmpty(mimeType)) {
            mimeType = "image/jpeg"
        }
        val realPath: String
        val resolver = contentResolver
        val values = ContentValues()
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
        values.put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis())
        values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
        if (isAtLeastQ) {
            values.put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + File.separator + AppConfig.APP_DIRNAME,
            )
            values.put(MediaStore.MediaColumns.IS_PENDING, 1)
            realPath = Environment.DIRECTORY_PICTURES + File.separator + AppConfig.APP_DIRNAME
        } else {
            val path = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                AppConfig.APP_DIRNAME,
            )
            realPath = path.toString()
            if (!FileUtils.ensureDirectory(path)) {
                Toast.makeText(this, R.string.error_cant_save_image, Toast.LENGTH_SHORT).show()
                return
            }
            values.put(MediaStore.MediaColumns.DATA, path.toString() + File.separator + filename)
        }
        val imageUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (imageUri == null) {
            Toast.makeText(this, R.string.error_cant_save_image, Toast.LENGTH_SHORT).show()
            return
        }
        if (!mGalleryProvider!!.save(page, UniFile.fromMediaUri(this, imageUri))) {
            try {
                resolver.delete(imageUri, null, null)
            } catch (e: Exception) {
                Log.e(TAG, "Error", e)
            }
            Toast.makeText(this, R.string.error_cant_save_image, Toast.LENGTH_SHORT).show()
            return
        } else if (isAtLeastQ) {
            val contentValues = ContentValues()
            contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(imageUri, contentValues, null, null)
        }
        Toast.makeText(
            this,
            getString(R.string.image_saved, realPath + File.separator + filename),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun saveImageTo(page: Int, original: Boolean = false) {
        lifecycleScope.launchIO {
            if (null == mGalleryProvider) {
                return@launchIO
            }
            val dir = AppConfig.getExternalTempDir()
            if (null == dir) {
                withUIContext {
                    Toast.makeText(
                        this@GalleryActivity,
                        R.string.error_cant_create_temp_file,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                return@launchIO
            }
            val file = if (original) {
                withUIContext {
                    Toast.makeText(
                        this@GalleryActivity,
                        R.string.start_download_original,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                mGalleryProvider!!.downloadOriginal(
                    page,
                    UniFile.fromFile(dir)!!,
                    mGalleryProvider!!.getImageFilename(page),
                )
            } else {
                mGalleryProvider!!.save(
                    page,
                    UniFile.fromFile(dir)!!,
                    mGalleryProvider!!.getImageFilename(page),
                )
            }
            if (file == null) {
                withUIContext {
                    Toast.makeText(
                        this@GalleryActivity,
                        R.string.error_cant_save_image,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                return@launchIO
            }
            val filename = file.name
            if (filename == null) {
                withUIContext {
                    Toast.makeText(
                        this@GalleryActivity,
                        R.string.error_cant_save_image,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                return@launchIO
            }
            try {
                withUIContext {
                    mCacheFileName = filename
                    saveImageToLauncher.launch(filename)
                }
            } catch (e: Throwable) {
                file.delete()
                mCacheFileName = null
                ExceptionUtils.throwIfFatal(e)
                withUIContext {
                    Toast.makeText(
                        this@GalleryActivity,
                        R.string.error_cant_find_activity,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private fun showPageDialog(page: Int) {
        val resources = this@GalleryActivity.resources
        val builder = MaterialAlertDialogBuilder(this@GalleryActivity)
        builder.setTitle(resources.getString(R.string.page_menu_title, page + 1))
        val items = arrayListOf<CharSequence>(
            getString(R.string.page_menu_refresh),
            getString(R.string.page_menu_share),
            getString(android.R.string.copy),
            getString(R.string.page_menu_save),
            getString(R.string.page_menu_save_to),
        )
        if (ACTION_EH == mAction && !Settings.getDownloadOriginImage(false)) {
            items.add(getString(R.string.page_menu_download_original))
        }
        pageDialogListener(builder, items.toTypedArray(), page)
        builder.show()
    }

    private fun pageDialogListener(
        builder: AlertDialog.Builder,
        items: Array<CharSequence>,
        page: Int,
    ) {
        builder.setItems(items) { _: DialogInterface?, which: Int ->
            if (mGalleryProvider == null) {
                return@setItems
            }
            when (which) {
                0 -> {
                    mGalleryProvider!!.removeCache(page)
                    mGalleryProvider!!.forceRequest(page)
                }
                1 -> shareImage(page)
                2 -> copyImage(page)
                3 -> saveImage(page)
                4 -> saveImageTo(page)
                5 -> saveImageTo(page, true)
            }
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        galleryDetailUrl?.let {
            outContent.webUri = it.toUri()
        }
    }

    internal fun showReadingMenu(): AlertDialog {
        val builder = MaterialAlertDialogBuilder(this)
        val helper = GalleryMenuHelper(builder.context)
        return builder.setTitle(R.string.reader_tools)
            .setView(helper.view)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, helper).show()
    }

    @SuppressLint("InflateParams")
    private inner class GalleryMenuHelper(context: Context?) : DialogInterface.OnClickListener {
        val view: View = LayoutInflater.from(context).inflate(R.layout.dialog_gallery_menu, null)
        private val mScreenRotation: ReaderOption = view.findViewById(R.id.screen_rotation)
        private val layoutChoices = ReaderLayoutChoices(view, Settings.readingDirection, Settings.doublePageMode)
        private val oneHandTaps: MaterialSwitch = view.findViewById(R.id.one_hand_taps)
        private val mDoublePageOffset: MaterialSwitch = view.findViewById(R.id.double_page_offset)
        private val mScaleMode: ReaderOption = view.findViewById(R.id.page_scaling)
        private val mStartPosition: ReaderOption = view.findViewById(R.id.start_position)
        private val mReadTheme: ReaderOption = view.findViewById(R.id.read_theme)
        private val mKeepScreenOn: MaterialSwitch = view.findViewById(R.id.keep_screen_on)
        private val mShowClock: MaterialSwitch = view.findViewById(R.id.show_clock)
        private val mShowProgress: MaterialSwitch = view.findViewById(R.id.show_progress)
        private val mShowBattery: MaterialSwitch = view.findViewById(R.id.show_battery)
        private val mPageInterval: Slider = view.findViewById(R.id.page_interval)
        private val mTurnPageInterval: Slider = view.findViewById(R.id.turn_page_interval)
        private val mVolumePage: MaterialSwitch = view.findViewById(R.id.volume_page)
        private val mVolumePageInterval: Slider = view.findViewById(R.id.volume_page_interval)
        private val mReverseVolumePage: MaterialSwitch = view.findViewById(R.id.reverse_volume_page)
        private val mReadingFullscreen: MaterialSwitch = view.findViewById(R.id.reading_fullscreen)
        private val mCustomScreenLightness: MaterialSwitch = view.findViewById(R.id.custom_screen_lightness)
        private val mScreenLightness: Slider = view.findViewById(R.id.screen_lightness)

        init {
            mScreenRotation.bind(R.array.screen_rotation_entries, Settings.screenRotation)
            mDoublePageOffset.isChecked = Settings.doublePageOffset
            oneHandTaps.isChecked = Settings.oneHandTaps
            mScaleMode.bind(R.array.page_scaling_entries, Settings.pageScaling, ::updateReadingOptionsVisibility)
            mStartPosition.bind(R.array.start_position_entries, Settings.startPosition)
            layoutChoices.changed = ::updateReadingOptionsVisibility
            updateReadingOptionsVisibility()
            mReadTheme.bind(R.array.read_theme_entries, Settings.readTheme)
            mKeepScreenOn.isChecked = Settings.keepScreenOn
            mShowClock.isChecked = Settings.showClock
            mShowProgress.isChecked = Settings.showProgress
            mShowBattery.isChecked = Settings.showBattery
            mPageInterval.bindValue(R.id.page_interval_value, Settings.pageInterval) {
                getString(R.string.reader_spacing_dp, it)
            }
            mTurnPageInterval.bindValue(R.id.turn_page_interval_value, Settings.turnPageInterval - 1) {
                getString(R.string.reader_timing_seconds, it + 1)
            }
            mVolumePage.isChecked = Settings.volumePage
            mVolumePage.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
                (mVolumePageInterval.parent as? ViewGroup)?.visibility = if (isChecked) View.VISIBLE else View.GONE
                mReverseVolumePage.visibility = if (isChecked) View.VISIBLE else View.GONE
            }
            (mVolumePageInterval.parent as? ViewGroup)?.visibility = if (Settings.volumePage) View.VISIBLE else View.GONE
            mVolumePageInterval.bindValue(R.id.volume_page_interval_value, Settings.volumePageInterval) {
                if (it == 0) getString(R.string.reader_key_every) else getString(R.string.reader_key_repeat, it + 1)
            }
            mReverseVolumePage.visibility = if (Settings.volumePage) View.VISIBLE else View.GONE
            mReverseVolumePage.isChecked = Settings.reverseVolumePage
            mReadingFullscreen.isChecked = Settings.readingFullscreen
            mCustomScreenLightness.isChecked = Settings.customScreenLightness
            mCustomScreenLightness.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
                (mScreenLightness.parent as View).isVisible = isChecked
            }
            mScreenLightness.bindValue(R.id.screen_lightness_value, Settings.screenLightness) { "$it / 200" }
            (mScreenLightness.parent as View).isVisible = Settings.customScreenLightness
        }

        private fun Slider.bindValue(labelId: Int, initial: Int, format: (Int) -> String) {
            val label = view.findViewById<TextView>(labelId)
            fun update(value: Float) {
                val display = format(value.toInt())
                label.text = display
                ViewCompat.setStateDescription(this, display)
            }
            value = initial.toFloat().coerceIn(valueFrom, valueTo)
            update(value)
            addOnChangeListener { _, current, _ -> update(current) }
        }

        private fun updateReadingOptionsVisibility() {
            val horizontal = layoutChoices.direction != GalleryView.LAYOUT_TOP_TO_BOTTOM
            mDoublePageOffset.isVisible = horizontal && layoutChoices.doublePage != DoublePageMode.NEVER
            mStartPosition.isVisible = horizontal && mScaleMode.selection != GalleryView.SCALE_FIT
        }

        override fun onClick(dialog: DialogInterface, which: Int) {
            if (mGalleryView == null) {
                return
            }
            val screenRotation = mScreenRotation.selection
            val layoutMode = layoutChoices.direction
            val doublePageMode = layoutChoices.doublePage
            val doublePageOffset = mDoublePageOffset.isChecked
            val scaleMode = GalleryView.sanitizeScaleMode(mScaleMode.selection)
            val startPosition =
                GalleryView.sanitizeStartPosition(mStartPosition.selection)
            val readTheme = mReadTheme.selection
            val keepScreenOn = mKeepScreenOn.isChecked
            val showClock = mShowClock.isChecked
            val showProgress = mShowProgress.isChecked
            val showBattery = mShowBattery.isChecked
            val pageInterval = mPageInterval.value.toInt()
            val turnPageInterval = mTurnPageInterval.value.toInt() + 1
            val volumePage = mVolumePage.isChecked
            val volumePageInterval = mVolumePageInterval.value.toInt()
            val reverseVolumePage = mReverseVolumePage.isChecked
            val readingFullscreen = mReadingFullscreen.isChecked
            val customScreenLightness = mCustomScreenLightness.isChecked
            val screenLightness = mScreenLightness.value.toInt()
            val oldReadingFullscreen = Settings.readingFullscreen
            val oldReadTheme = Settings.readTheme
            Settings.putScreenRotation(screenRotation)
            Settings.putReadingDirection(layoutMode)
            Settings.oneHandTaps = oneHandTaps.isChecked
            Settings.putDoublePageMode(doublePageMode)
            Settings.putDoublePageOffset(doublePageOffset)
            Settings.putPageScaling(scaleMode)
            Settings.putStartPosition(startPosition)
            Settings.putReadTheme(readTheme)
            Settings.putKeepScreenOn(keepScreenOn)
            Settings.putShowClock(showClock)
            Settings.putShowProgress(showProgress)
            Settings.putShowBattery(showBattery)
            Settings.putPageInterval(pageInterval)
            Settings.putTurnPageInterval(turnPageInterval)
            Settings.putVolumePage(volumePage)
            Settings.putVolumePageInterval(volumePageInterval)
            Settings.putReverseVolumePage(reverseVolumePage)
            Settings.putReadingFullscreen(readingFullscreen)
            Settings.putCustomScreenLightness(customScreenLightness)
            Settings.putScreenLightness(screenLightness)
            requestedOrientation = when (screenRotation) {
                0 -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                3 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            mGalleryView!!.layoutMode = layoutMode
            mGalleryView!!.setOneHandTaps(oneHandTaps.isChecked)
            mGalleryView!!.setDoublePageOffset(doublePageOffset)
            mGalleryView!!.setDoublePageEnabled(DoublePageMode.isEnabled(doublePageMode, resources.configuration.orientation))
            mGalleryView!!.setScaleMode(scaleMode)
            mGalleryView!!.setStartPosition(startPosition)
            if (keepScreenOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            mClock?.visibility = if (showClock) View.VISIBLE else View.GONE
            mProgress?.visibility = if (showProgress) View.VISIBLE else View.GONE
            mBattery?.visibility = if (showBattery) View.VISIBLE else View.GONE
            val pageIntervalPixels = LayoutUtils.dp2pix(this@GalleryActivity, pageInterval.toFloat())
            mGalleryView!!.setPagerInterval(pageIntervalPixels)
            mGalleryView!!.setScrollInterval(pageIntervalPixels)
            mTurnPageIntervalVal = turnPageInterval
            setScreenLightness(customScreenLightness, screenLightness)
            // Update slider
            mLayoutMode = layoutMode
            updateSlider()
            updateProgress()
            if (oldReadingFullscreen != readingFullscreen || oldReadTheme != readTheme) {
                recreate()
            }
        }
    }

    private inner class NotifyTask : Runnable {
        private var mKey = 0
        private var mValue = 0
        private var mEndIndex = 0
        private var source: GalleryProvider2? = null

        fun setData(key: Int, value: Int, endIndex: Int = value, provider: GalleryProvider2? = null) {
            source = provider
            mKey = key
            mValue = value
            mEndIndex = endIndex
        }

        private fun onTapMenuArea() {
            showReadingMenu()
        }

        private fun onTapSliderArea() {
            if (mSeekBarPanel == null || mSize <= 0 || mCurrentIndex < 0) {
                return
            }
            SimpleHandler.getInstance().removeCallbacks(mHideSliderRunnable)
            if (mSeekBarPanel!!.isVisible) {
                hideSlider(mSeekBarPanel!!)
            } else {
                showSlider(mSeekBarPanel!!)
                SimpleHandler.getInstance().postDelayed(mHideSliderRunnable, HIDE_SLIDER_DELAY)
            }
        }

        private fun onTapErrorText(index: Int) {
            if (mGalleryProvider != null) {
                mGalleryProvider!!.forceRequest(index)
            }
        }

        private fun onLongPressPage(index: Int) {
            showPageDialog(index)
        }

        override fun run() {
            if (source != null && source !== mGalleryProvider) return
            source = null
            when (mKey) {
                NOTIFY_KEY_LAYOUT_MODE -> {
                    mLayoutMode = mValue
                    updateSlider()
                    updateProgress()
                }
                NOTIFY_KEY_SIZE -> {
                    mSize = mValue
                    updateSlider()
                    updateProgress()
                }
                NOTIFY_KEY_CURRENT_INDEX -> {
                    mGalleryProvider?.putStartPage(mValue)
                    mCurrentIndex = mValue
                    mCurrentEndIndex = mEndIndex
                    updateSlider()
                    updateProgress()
                }
                NOTIFY_KEY_TAP_MENU_AREA -> onTapMenuArea()
                NOTIFY_KEY_TAP_SLIDER_AREA -> onTapSliderArea()
                NOTIFY_KEY_TAP_ERROR_TEXT -> onTapErrorText(mValue)
                NOTIFY_KEY_LONG_PRESS_PAGE -> onLongPressPage(mValue)
            }
            mNotifyTaskPool.push(this)
        }
    }

    private inner class GalleryAdapter(glRootView: GLRootView, private val source: GalleryProvider2) : SimpleAdapter(glRootView, source) {
        val galleryId = mGalleryInfo?.gid
        val reading = VisibleReading(source.size) {
            // Checkpoint successful displays while foreground. Pause/switch can consume the
            // same pending event first, and obsolete adapters must never write another book.
            if (galleryId != null) SimpleHandler.getInstance().post {
                if (mGalleryAdapter === this) saveReadingMark()
            }
        }

        override fun onImageShown(index: Int) {
            reading.shown(index)
        }

        override fun onViewport(first: Int, last: Int) {
            super.onViewport(first, last)
            reading.viewport(first, last)
        }

        override fun onUnbind(view: com.hippo.glgallery.GalleryPageView, index: Int) {
            reading.unbind(index)
            super.onUnbind(view, index)
        }

        override fun onDataChanged() {
            super.onDataChanged()
            val task = mNotifyTaskPool.pop() ?: NotifyTask()
            task.setData(NOTIFY_KEY_SIZE, source.size, provider = source)
            SimpleHandler.getInstance().post(task)
        }
    }

    companion object {
        internal fun initialPage(restored: Int, requested: Int, saved: Int, count: Int): Int {
            if (count <= 0) return 0
            return (restored.takeIf { it >= 0 } ?: requested.takeIf { it >= 0 } ?: saved).coerceIn(0, count - 1)
        }

        private val TAG = GalleryActivity::class.java.simpleName
        const val ACTION_EH = "eh"
        const val KEY_ACTION = "action"
        const val KEY_FILENAME = "filename"
        const val KEY_URI = "uri"
        const val KEY_GALLERY_INFO = "gallery_info"
        const val KEY_PAGE = "page"
        private const val KEY_JUMP_ORIGIN = "jump_origin"
        const val KEY_CURRENT_INDEX = "current_index"
        private const val SLIDER_ANIMATION_DURING: Long = 150
        private const val HIDE_SLIDER_DELAY: Long = 3000
        private const val NOTIFY_KEY_LAYOUT_MODE = 0
        private const val NOTIFY_KEY_SIZE = 1
        private const val NOTIFY_KEY_CURRENT_INDEX = 2
        private const val NOTIFY_KEY_TAP_SLIDER_AREA = 3
        private const val NOTIFY_KEY_TAP_MENU_AREA = 4
        private const val NOTIFY_KEY_TAP_ERROR_TEXT = 5
        private const val NOTIFY_KEY_LONG_PRESS_PAGE = 6
    }
}
