package com.hippo.glgallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Debug
import android.net.ConnectivityManager
import android.os.SystemClock
import android.view.ViewGroup
import androidx.collection.LruCache
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import coil3.disk.DiskCache
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.getImageKey
import com.hippo.ehviewer.gallery.EhGalleryProvider
import com.hippo.ehviewer.spider.ProgressFiles
import com.hippo.ehviewer.spider.SpiderDen
import com.hippo.ehviewer.spider.SpiderInfo
import com.hippo.ehviewer.spider.SpiderQueen
import com.hippo.ehviewer.spider.readFromCache
import com.hippo.ehviewer.spider.saveToCache
import com.hippo.ehviewer.ui.SettingsActivity
import com.hippo.glview.image.GLImageMovableTextView
import com.hippo.glview.image.ImageWrapper
import com.hippo.glview.view.GLRoot
import com.hippo.glview.view.GLRootView
import com.hippo.glview.view.GLView
import com.hippo.glview.widget.GLProgressView
import com.hippo.image.Image
import com.hippo.unifile.UniFile
import com.hippo.unifile.openInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.json.JSONObject
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Stub only the page URL lookup. Images travel over loopback TLS into the real reader cache. */
class ReaderPipelineTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val count = 6
    private val fixture = BaseGalleryInfo(gid = -System.nanoTime(), token = "offline", pages = count)
    private val calls = AtomicIntegerArray(count)
    private val decodes = AtomicIntegerArray(count)
    private val partial = CountDownLatch(1)
    private val resume = CountDownLatch(1)
    private val events = CopyOnWriteArrayList<String>()
    private val frames = CopyOnWriteArrayList<Frame>()
    private val label = GLImageMovableTextView::class.java.getDeclaredField("mText").apply { isAccessible = true }
    private val stale = CopyOnWriteArrayList<GLRoot.OnGLIdleListener>()
    private lateinit var root: GLRootView
    private lateinit var gallery: GalleryView
    private lateinit var provider: EhGalleryProvider
    private lateinit var queen: SpiderQueen
    private var start = 0L
    private val now get() = SystemClock.uptimeMillis() - start
    private fun event(message: String) { events.add("$now $message") }
    private var stress = false
    private val directory = File(ctx.cacheDir, "reader-${fixture.gid}")
    private val images = CopyOnWriteArrayList<Image>()
    private val ticks = CopyOnWriteArrayList<Long>()
    @Volatile private var sampling = false
    @Volatile private var viewport = -1..-1
    @Suppress("UNCHECKED_CAST")
    private val cache by lazy {
        GalleryProvider::class.java.getDeclaredField("mImageCache").apply { isAccessible = true }
            .get(provider) as LruCache<Int, ImageWrapper>
    }
    private data class Frame(val ms: Long, val index: Int, val state: String, val width: Int, val height: Int)
    private fun width(index: Int) = if (!stress) 320 + 16 * index else when (index) {
        0 -> 1408
        1 -> 896
        else -> 960 + 16 * index
    }
    private fun height(index: Int) = if (!stress) 600 else when (index) {
        0 -> 3072
        1 -> 8192
        else -> 1280
    }
    private val png by lazy { List(count, ::makeImage) }
    private fun makeImage(index: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width(index), height(index), Bitmap.Config.ARGB_8888)
        if (stress) {
            val canvas = Canvas(bitmap)
            val paint = Paint().apply { textSize = 52f }
            canvas.drawColor(0xffeff8f5.toInt())
            for (y in 0 until bitmap.height step 128) {
                paint.color = 0xff006040.toInt() + index * 0x150010 + y % 1280
                canvas.drawRect(0f, y.toFloat(), bitmap.width.toFloat(), y + 2f, paint)
                canvas.drawText("Page $index / row $y", 40f, y + 76f, paint)
            }
        } else {
            val pixels = IntArray(bitmap.width * bitmap.height) { -0x1000000 or ((it * 7919 + index) and 0xffffff) }
            bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }
        return ByteArrayOutputStream().apply {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, this)
            bitmap.recycle()
        }.toByteArray()
    }

    private fun send(socket: Socket) = socket.use {
        it.soTimeout = 8000
        val lines = it.getInputStream().bufferedReader()
        val index = lines.readLine().substringAfter("GET /").substringBefore(' ').toInt()
        while (!lines.readLine().isNullOrEmpty()) Unit
        val number = calls.incrementAndGet(index)
        val fail = !stress && index == 5 && number == 1
        val status = if (fail) "429 Too Many Requests" else "200 OK"
        val data = if (fail) byteArrayOf() else png[index]
        event("GET $index attempt=$number status=$status bytes=${data.size}")
        val out = it.getOutputStream()
        out.write("HTTP/1.1 $status\r\nContent-Type: image/png\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray())
        if (stress) {
            val chunk = (data.size + 3) / 4
            for (offset in data.indices step chunk) {
                Thread.sleep(60)
                out.write(data, offset, minOf(chunk, data.size - offset))
                out.flush()
            }
        } else if (index == 2) {
            val half = data.size / 2
            out.write(data, 0, half)
            out.flush()
            check(resume.await(12, TimeUnit.SECONDS))
            Thread.sleep(120)
            out.write(data, half, data.size - half)
        } else out.write(data)
        out.flush()
    }

    private fun metadata(port: Int) = Interceptor { chain ->
        val request = chain.request()
        val api = request.method == "POST"
        val index = if (api) {
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            JSONObject(buffer.readUtf8()).getInt("page") - 1
        } else request.url.encodedPath.substringAfterLast('-').toInt() - 1
        event("metadata $index api=$api")
        val img = "<img src=\"https://127.0.0.1:$port/$index\" style=\"\">"
        val body = if (api) JSONObject().put("i3", img).put("i6", "").toString() else "$img var showkey=\"local\";"
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
    }

    private val listener = object : SpiderQueen.OnSpiderListener {
        override fun onGetPages(pages: Int) = Unit
        override fun onGet509(index: Int) = Unit
        override fun onFinish(finished: Int, downloaded: Int, total: Int) = Unit
        override fun onPageDownload(index: Int, contentLength: Long, receivedSize: Long, bytesRead: Int) {
            event("body $index $receivedSize/$contentLength")
            if (index == 2 && receivedSize < contentLength) partial.countDown()
        }
        override fun onPageSuccess(index: Int, finished: Int, downloaded: Int, total: Int) = event("commit $index")
        override fun onPageFailure(index: Int, error: String?, finished: Int, downloaded: Int, total: Int) = event("failure $index")
        override fun onGetImageSuccess(index: Int, image: Image?) {
            decodes.incrementAndGet(index)
            if (stress) images.add(checkNotNull(image))
            event("decoded $index size=${image?.width}x${image?.height}")
        }
        override fun onGetImageFailure(index: Int, error: String?) = event("decode failed $index")
    }

    private fun record(i: Int) {
        val page = gallery.findPageByIndex(i) ?: return
        val info = page.getComponent(1)
        val progress = info.getComponent(2) as GLProgressView
        val state = when {
            info.visibility == GLView.VISIBLE -> when {
                page.isError -> "error"
                progress.isIndeterminate -> "spinner"
                else -> "progress:${label.get(info.getComponent(0))}"
            }
            page.isLoaded && page.imageView.isLoaded -> "image"
            else -> "blank"
        }
        val texture = page.imageView.imageTexture
        frames.add(Frame(now, i, state, texture?.width ?: 0, texture?.height ?: 0))
    }

    private fun attach(context: Context) {
        root = object : GLRootView(context) {
            override fun addOnGLIdleListener(listener: GLRoot.OnGLIdleListener) {
                if (Thread.currentThread() === heldThread) stale.add(listener) else super.addOnGLIdleListener(listener)
            }
        }
        val adapter = object : SimpleAdapter(root, provider) {
            override fun onViewport(first: Int, last: Int) {
                if (sampling) {
                    ticks.add(System.nanoTime())
                    root.requestRender()
                }
                viewport = first..last
                if (first >= 0) for (index in viewport) record(index)
                super.onViewport(first, last)
            }
            override fun onPageSucceed(index: Int, image: ImageWrapper) {
                event("GL success $index width=${image.width}")
                // Bound a failed run even if a recycled delivery keeps requesting the same page.
                if (stress && image.isImageRecycled) {
                    event("recycled before display $index")
                    cache.resize(96 shl 20)
                }
                super.onPageSucceed(index, image)
            }
            override fun onPageFailed(index: Int, error: String?) {
                event("GL failure $index stale=${error == "old"}")
                super.onPageFailed(index, error)
            }
            override fun onImageShown(index: Int) = event("texture $index")
        }
        gallery = GalleryView.Builder(context, adapter).setListener(object : GalleryView.Listener {
            override fun onTapErrorText(index: Int) = provider.forceRequest(index)
            override fun onUpdateCurrentIndex(index: Int, endIndex: Int) = Unit
            override fun onTapMenuArea() = Unit
            override fun onTapSliderArea() = Unit
            override fun onLongPressPage(index: Int) = Unit
        }).build()
        gallery.setOneHandTaps(true)
        provider.setListener(adapter)
        provider.setGLRoot(root)
        root.setContentPane(gallery)
    }

    @Volatile private var heldThread: Thread? = null

    private fun waitFor(description: String, condition: () -> Boolean) {
        repeat(600) {
            if (condition()) return
            Thread.sleep(10)
        }
        error("Waiting for $description: ${frames.takeLast(4)}, ${events.takeLast(5)}")
    }

    private fun visit(index: Int, state: String = "image", hot: Boolean = false) {
        val from = frames.size
        event("turn $index")
        gallery.setCurrentPage(index)
        waitFor("$index $state") { frames.lastOrNull()?.let { frames.size > from && it.index == index && it.state.startsWith(state) } == true }
        val visible = frames.drop(from).filter { it.index == index }
        if (hot) assertEquals("cache hit $index", "image", visible.first().state)
        event("visible $index $state wait=${visible.last().ms - visible.first().ms} hot=$hot")
    }

    private fun exercise() {
        waitFor("first image") { frames.any { it.index == 0 && it.state == "image" } }
        waitFor("preloaded 1") { 1 in queen.mSpiderDen }
        assertEquals(0, decodes[1])
        visit(1)
        assertTrue(partial.await(6, TimeUnit.SECONDS))
        visit(2, "progress")
        assertTrue(frames.any { it.index == 2 && it.state.startsWith("progress:") && '%' in it.state })
        visit(1, hot = true)
        visit(2, "blank")
        visit(3)
        assertEquals(0, decodes[2])
        visit(2, "blank")
        visit(1, hot = true)
        visit(2, "blank")
        event("release body 2")
        resume.countDown()
        waitFor("slow 2") { frames.any { it.index == 2 && it.state == "image" } }
        visit(3, hot = true)
        // Keep the warm reversal distinct from cancellation before headers arrive.
        waitFor("preloaded 4") { 4 in queen.mSpiderDen }
        assertEquals(0, decodes[4])
        for (i in listOf(2, 1, 0, 1, 2, 3)) visit(i, hot = true)
        visit(5, "error")
        heldThread = Thread.currentThread()
        try {
            provider.notifyPagePercent(5, .99f)
            provider.notifyPageFailed(5, "old")
        } finally { heldThread = null }
        assertEquals(2, stale.size)
        event("tap retry 5")
        gallery.onSingleTapConfirmed(240f, 360f)
        waitFor("retry GET") { calls[5] == 2 }
        event("release stale progress and failure")
        stale.forEach(root::addOnGLIdleListener)
        waitFor("retry image") { frames.any { it.index == 5 && it.state == "image" } }
        visit(4)
        visit(5, hot = true)
        visit(4, hot = true)
        assertEquals(listOf(1, 1, 1, 1, 1, 2), List(count) { calls[it] })
        assertEquals(List(count) { 1 }, List(count) { decodes[it] })
        assertTrue(frames.none { "100%" in it.state || "99%" in it.state })
        assertTrue(frames.filter { it.index in listOf(1, 4) }.all { it.state == "image" || it.state == "blank" })
        assertTrue(frames.filter { it.state == "image" }.all { it.width == width(it.index) })
        assertEquals(1, events.count { "GL failure" in it })
        assertFalse(events.any { "stale=true" in it })
        for (index in 0 until count) {
            val source = checkNotNull(queen.mSpiderDen.getImageSource(index))
            source.use { assertArrayEquals(png[index], it.source.openInputStream().use { stream -> stream.readBytes() }) }
        }
        event("PASS GET=$calls decoded=$decodes bytes=${png.sumOf { it.size }}")
    }

    private fun memory(label: String) {
        val runtime = Runtime.getRuntime()
        event("memory $label java=${runtime.totalMemory() - runtime.freeMemory()} native=${Debug.getNativeHeapAllocatedSize()} " +
            "pssKiB=${Debug.getPss()} cache=${cache.size()} live=${images.count { !it.isRecycled }}")
    }

    private fun phase(name: String, target: Int, work: () -> Unit) {
        val startTick = ticks.size
        val from = now
        val gets = List(count) { calls[it] }
        val mark = frames.size
        sampling = true
        root.requestRender()
        try {
            work()
            Thread.sleep(300)
        } finally { sampling = false }
        val gaps = ticks.drop(startTick).zipWithNext { a, b -> (b - a) / 1e6 }.sorted()
        check(gaps.isNotEmpty())
        val period = 1000.0 / root.display.refreshRate
        val missed = gaps.sumOf { ((it / period).roundToInt() - 1).coerceAtLeast(0) }
        val delta = List(count) { calls[it] - gets[it] }
        val bytes = delta.indices.sumOf { delta[it] * png[it].size }
        val first = frames.drop(mark).first { it.index == target && it.state == "image" }.ms - from
        event("phase $name duration=${now - from} firstVisibleMs=$first GET=${delta.sum()} bytes=$bytes " +
            "periodMs=$period gaps=${gaps.size} p50=${gaps[gaps.size / 2]} p95=${gaps[gaps.size * 95 / 100]} " +
            "max=${gaps.last()} missed=$missed")
        event("intervalsMs $name ${gaps.joinToString()}")
        memory(name)
        val shot = inst.uiAutomation.takeScreenshot()
        File(ctx.cacheDir, "stress-$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shot.recycle()
    }

    private fun largePages() {
        phase("cold", 0) {
            waitFor("large page") { frames.any { it.index == 0 && it.state == "image" } }
            assertEquals(1, decodes[0])
            event("first image from attach=${frames.first { it.state == "image" }.ms}ms")
            cache.resize(96 shl 20)
            cache.evictAll()
        }
        check(directory.mkdir())
        queen.mSpiderDen.downloadDir = UniFile.fromFile(directory)
        phase("download", 1) {
            inst.runOnMainSync { SpiderQueen.obtainSpiderQueen(fixture, SpiderQueen.MODE_DOWNLOAD) }
            try {
                visit(1)
                visit(5)
                visit(1)
                waitFor("all downloads") { queen.mPageStateArray.all { it == SpiderQueen.STATE_FINISHED } }
                repeat(count) { i ->
                    assertArrayEquals(png[i], File(directory, SpiderDen.perFilename(i, ".png")).readBytes())
                }
            } finally { inst.runOnMainSync { SpiderQueen.releaseSpiderQueen(queen, SpiderQueen.MODE_DOWNLOAD) } }
        }
        phase("jumps", 4) {
            for (i in listOf(4, 0, 3, 5, 2, 0, 4)) visit(i)
        }
        val warm = decodes.toString()
        phase("reverse", 3) {
            repeat(2) { for (i in listOf(3, 2, 1, 0, 1, 2, 3, 4)) visit(i, hot = true) }
        }
        phase("pairs", 0) {
            gallery.setDoublePageEnabled(true)
            for (i in listOf(0, 2, 4, 2)) {
                gallery.setCurrentPage(i)
                waitFor("pair $i") {
                    val pair = frames.takeLast(2)
                    viewport == i..i+1 && pair.map { it.index } == listOf(i, i+1) && pair.all { it.state == "image" }
                }
                Thread.sleep(100)
            }
        }
        phase("scroll", 0) {
            gallery.setLayoutMode(GalleryView.LAYOUT_TOP_TO_BOTTOM)
            for (i in listOf(0, 1, 2, 3, 4, 2)) {
                gallery.setCurrentPage(i)
                waitFor("scroll $i") { viewport.first == i && frames.takeLast(2).any { it.index == i && it.state == "image" } }
                Thread.sleep(100)
            }
            check(viewport.last > viewport.first)
        }
        assertEquals(warm, decodes.toString())
        provider.trimMemory()
        memory("evicted")
        check(cache.size() == 0)
        check(images.count { !it.isRecycled } in 1 until count)
        gallery.setLayoutMode(GalleryView.LAYOUT_LEFT_TO_RIGHT)
        gallery.setDoublePageEnabled(false)
        visit(0)
        memory("reload")
        assertEquals(List(count) { 1 }, List(count) { calls[it] })
        assertTrue(frames.none { "100%" in it.state || it.state == "error" })
        val displayed = frames.filter { it.state == "image" }
        check(displayed.map { it.index }.toSet().size == count)
        check(displayed.all { it.width == width(it.index) && it.height == height(it.index) })
        event("totals GET=$calls decoded=$decodes bytes=${png.sumOf { it.size }}")
        assertFalse(events.any { "recycled before display" in it })
        assertEquals(listOf(3, 1, 1, 1, 1, 1), List(count) { decodes[it] })
    }

    @Test fun largePagesUnderPressure() = pipeline(true)
    @Test fun reverseWhileReceiving() = pipeline(false)

    private fun pipeline(large: Boolean) {
        stress = large
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        check(png.size == count)
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val saved = listOf("smart_preload", Settings.KEY_PRELOAD_IMAGE, Settings.KEY_MULTI_THREAD_DOWNLOAD,
            Settings.KEY_DOWNLOAD_DELAY).associateWith { prefs.all[it] }
        val address = "127.0.0.1"
        val cert = HeldCertificate.Builder().addSubjectAlternativeName(address).build()
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .readTimeout(15, TimeUnit.SECONDS).build()
        val server = tls.sslContext().serverSocketFactory.createServerSocket(0, 8, InetAddress.getByName(address))
        val pool = Executors.newCachedThreadPool()
        val api = EhApplication.okHttpClient
        val interceptors = api.javaClass.getDeclaredField("interceptors").apply { isAccessible = true }
        val original = api.interceptors
        try {
            interceptors.set(api, listOf(metadata(server.localPort)))
            prefs.edit().putBoolean("smart_preload", false).putString(Settings.KEY_PRELOAD_IMAGE, if (stress) "0" else "1")
                .putString(Settings.KEY_MULTI_THREAD_DOWNLOAD, "2").putString(Settings.KEY_DOWNLOAD_DELAY, "0").apply()
            SpiderInfo(fixture.gid, fixture.token, count, (0 until count).associateWith { "local$it" }.toMutableMap()).saveToCache()
            check(readFromCache(fixture.gid)?.pages == count)
            provider = EhGalleryProvider(fixture)
            inst.runOnMainSync { provider.start() }
            runBlocking { withTimeout(5000) { check(provider.awaitReady()) } }
            queen = EhGalleryProvider::class.java.getDeclaredField("mSpiderQueen").apply { isAccessible = true }.get(provider) as SpiderQueen
            SpiderDen::class.java.getDeclaredField("imageClient").apply { isAccessible = true }.set(queen.mSpiderDen, client)
            queen.addOnSpiderListener(listener)
            pool.submit {
                while (!server.isClosed) {
                    val socket = server.accept()
                    pool.submit { runCatching { send(socket) }.onFailure { event("server failure $it") } }
                }
            }
            ActivityScenario.launch(SettingsActivity::class.java).use { host ->
                if (stress) {
                    cache.resize(12 shl 20)
                    start = SystemClock.uptimeMillis()
                    memory("baseline")
                }
                host.onActivity {
                    start = SystemClock.uptimeMillis()
                    attach(it)
                    it.addContentView(root, ViewGroup.LayoutParams(480, 720))
                }
                try { if (stress) largePages() else exercise() } finally {
                    host.onActivity {
                        root.lockRenderThread()
                        try {
                            provider.setListener(null)
                            root.setContentPane(null)
                        } finally { root.unlockRenderThread() }
                    }
                }
            }
        } finally {
            resume.countDown()
            if (::queen.isInitialized) queen.removeOnSpiderListener(listener)
            if (::provider.isInitialized) inst.runOnMainSync { provider.stop() }
            interceptors.set(api, original)
            server.close()
            pool.shutdownNow()
            repeat(count) { EhApplication.imageCache.remove(getImageKey(fixture.gid, it)) }
            val edit = prefs.edit()
            saved.forEach { (key, value) ->
                when (value) {
                    null -> edit.remove(key)
                    is Boolean -> edit.putBoolean(key, value)
                    is String -> edit.putString(key, value)
                }
            }
            check(edit.commit())
            val log = File(ctx.cacheDir, if (stress) "stress.log" else "pipeline.log")
            // stop() keeps the queen alive for three seconds, then writes a final resume record.
            if (::queen.isInitialized) {
                waitFor("delayed queen release") { queen.coroutineContext[Job]?.isCancelled == true }
                inst.waitForIdleSync()
                runBlocking { ProgressFiles.await(fixture.gid) }
            }
            val cache = Class.forName("com.hippo.ehviewer.spider.SpiderInfoKt")
                .getDeclaredMethod("getSpiderInfoCache").apply { isAccessible = true }.invoke(null) as DiskCache
            cache.remove(fixture.gid.toString())
            directory.deleteRecursively()
            if (stress && ::provider.isInitialized) memory("stopped")
            log.writeText(events.joinToString("\n") + "\n" + frames.joinToString("\n"))
            if (stress && ::provider.isInitialized) {
                assertEquals(0, this.cache.size())
                check(images.all { it.isRecycled })
            }
        }
    }
}
