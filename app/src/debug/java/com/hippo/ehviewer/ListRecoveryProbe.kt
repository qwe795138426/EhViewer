package com.hippo.ehviewer

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.provider.Settings.Global
import android.util.Log
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.startup.Initializer
import com.hippo.easyrecyclerview.LayoutManagerUtils
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.parser.GalleryListParser
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.scene.GalleryAdapter
import com.hippo.ehviewer.ui.scene.GalleryListScene
import com.hippo.widget.ContentLayout
import java.io.File

/** Driven by tools/list-recovery.py. No exported entry or persistent test query. */
class ListRecoveryProbe : Initializer<Unit>, Application.ActivityLifecycleCallbacks {
    override fun dependencies() = emptyList<Class<out Initializer<*>>>()
    private lateinit var phase: String
    private var requests = 0
    private val tag = "ListProbe"
    private val keyword = "synthetic-probe-6831"

    override fun create(context: Context) {
        if (Build.VERSION.SDK_INT != 30 || Build.HARDWARE !in setOf("ranchu", "goldfish")) return
        val marker = File(context.cacheDir, "zh-recovery")
        if (!marker.isFile || marker.length() > 20) return
        phase = marker.readText().trim()
        if (phase !in setOf("seed", "hold", "same", "move", "missing", "empty")) return
        if (!marker.delete()) return
        if (Global.getInt(context.contentResolver, Global.AIRPLANE_MODE_ON, 0) != 1 ||
            context.getSystemService(ConnectivityManager::class.java).activeNetwork != null) return
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityPreCreated(activity: Activity, state: Bundle?) {
        if (activity !is MainActivity) return
        Log.i(tag, "create phase=$phase task=${activity.taskId} saved=${state != null}")
        activity.supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentPreAttached(fm: FragmentManager, f: Fragment, context: Context) {
                if (f !is GalleryListScene) return
                if (phase == "seed" && state == null) {
                    val query = ListUrlBuilder(mode = ListUrlBuilder.MODE_SUBSCRIPTION, category = EhUtils.MANGA,
                        advanceSearch = 0, minRating = 4, pageFrom = 8, pageTo = 55).apply {
                        this.keyword = this@ListRecoveryProbe.keyword
                        setIndex("900")
                    }
                    f.requireArguments().apply {
                        putString(GalleryListScene.KEY_ACTION, GalleryListScene.ACTION_LIST_URL_BUILDER)
                        putParcelable(GalleryListScene.KEY_LIST_URL_BUILDER, query)
                    }
                }
                f.requestPage = { url, id -> request(f, Uri.parse(url), id) }
            }
        }, false)
    }

    private fun request(scene: GalleryListScene, uri: Uri, id: Int) {
        val matched = uri.path == "/watched" && uri.getQueryParameter("f_search") == keyword &&
            uri.getQueryParameter("f_cats") == "1019" && uri.getQueryParameter("advsearch") == "1" &&
            uri.getQueryParameter("f_srdd") == "4" && uri.getQueryParameter("f_spf") == "8" && uri.getQueryParameter("f_spt") == "55"
        val next = uri.getQueryParameter("next")
        val prev = uri.getQueryParameter("prev")
        val cursor = when {
            next == null && prev == null -> "first"
            next in setOf("900", "800", "700") -> "next-$next"
            prev == "900" -> "prev-900"
            else -> "unexpected"
        }
        Log.i(tag, "request=${++requests} phase=$phase queryAndFilters=$matched cursor=$cursor")
        if (!matched || phase == "hold" || requests > 3) return
        val start = when {
            phase == "empty" -> null
            phase == "missing" -> 9929L
            phase == "move" && prev == "900" -> 9961L
            phase == "move" -> 9900L
            next == "900" || next == null -> 10000L
            else -> 9940L
        }
        val sample = GalleryListParser.Result().apply {
            if (phase == "seed" && next == "900") this.next = "800"
            if (phase == "move" && prev == null) this.prev = "900"
            if (start != null) repeat(60) { i ->
                val gid = start - i
                if (phase != "missing" || gid != 9928L) {
                    galleryInfoList.add(BaseGalleryInfo(gid = gid, token = "test-token", title = "Sample $gid",
                        uploader = "probe-only-row-" + "x".repeat(512), category = EhUtils.MANGA, thumbWidth = 600, thumbHeight = 960))
                }
            }
        }
        val list = scene.requireView().findViewById<ContentLayout>(R.id.content_layout).recyclerView
        list.post {
            if (!scene.isAdded) return@post
            scene.onGetGalleryListSuccess(sample, id)
            if (phase == "seed") list.postDelayed({
                if (next == "900") list.scrollToPosition(59) else {
                    list.stopScroll()
                    LayoutManagerUtils.scrollToPositionWithOffset(list.layoutManager!!, 72, -list.paddingTop - 80)
                }
            }, 280)
            list.postDelayed({ report(scene.requireActivity()) }, 850)
        }
    }

    private fun report(activity: Activity) {
        val list = activity.findViewById<ContentLayout>(R.id.content_layout)?.recyclerView ?: return
        val adapter = list.adapter as? GalleryAdapter ?: return
        val child = (0 until list.childCount).map { list.getChildAt(it) }.firstOrNull { it.bottom > 0 }
        val position = child?.let { list.getChildAdapterPosition(it) } ?: -1
        val gid = if (position < 0) null else adapter.getDataAt(position)?.gid
        val anchor = if (gid in 9800L..10000L) gid else null
        Log.i(tag, "display phase=$phase task=${activity.taskId} count=${adapter.itemCount} pos=$position gid=$anchor top=${child?.top} requests=$requests")
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity is MainActivity) activity.window.decorView.postDelayed({ report(activity) }, 1350)
    }

    override fun onActivityPostSaveInstanceState(activity: Activity, outState: Bundle) {
        if (activity !is MainActivity) return
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(outState)
            val bytes = parcel.dataSize()
            val raw = runCatching { parcel.marshall().toString(Charsets.UTF_16LE) }.getOrNull()
            Log.i(tag, "saved task=${activity.taskId} bytes=$bytes containsRows=${raw?.contains("probe-only-row-")} queryInTask=${raw?.contains(keyword)}")
        } finally {
            parcel.recycle()
        }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
