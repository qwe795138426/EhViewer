package com.hippo.ehviewer.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Log
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import com.hippo.ehviewer.client.getThumbKey
import com.hippo.widget.LoadImageView
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CoverRequestTest {
    @Test fun cacheCancelAndLateResult() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val fetches = CopyOnWriteArrayList<String>()
        val start = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val release = CompletableDeferred<Unit>()
        val testLoader = ImageLoader.Builder(inst.targetContext).components {
            add(Fetcher.Factory<Uri> { uri, _, _ ->
                Fetcher {
                    val name = uri.toString().substringAfterLast('/')
                    fetches.add(name)
                    if (name == "slow") {
                        val job = currentCoroutineContext().job
                        start.countDown()
                        withContext(NonCancellable) {
                            release.await()
                            if (job.isCancelled) finish.countDown()
                        }
                    }
                    val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(when (name) { "a" -> Color.RED; "b" -> Color.BLUE; else -> Color.GREEN })
                    ImageFetchResult(bitmap.asImage(), false, DataSource.DISK)
                }
            })
        }.build()
        try {
            ActivityScenario.launch(SettingsActivity::class.java).use { main ->
                lateinit var view: LoadImageView
                main.onActivity { activity ->
                    view = object : LoadImageView(activity) { override val loader get() = testLoader }
                    activity.addContentView(view, ViewGroup.LayoutParams(128, 128))
                }
                inst.waitForIdleSync()
                fun bind(name: String) {
                    val url = "fixture://cover/$name"
                    view.bindCover(getThumbKey(17, url), url)
                    view.startCover(false)
                }
                fun expect(color: Int) {
                    val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                    repeat(100) {
                        main.onActivity { image.eraseColor(Color.TRANSPARENT); view.draw(Canvas(image)) }
                        if (image.getPixel(64, 64) == color) return
                        Thread.sleep(30)
                    }
                    assertEquals("fetches=$fetches", color, image.getPixel(64, 64))
                }
                // Positive control: identical GID-only keys incorrectly reuse red for URL b.
                val oldKey = "preview:large:17:0"
                main.onActivity { view.bindCover(oldKey, "fixture://cover/a") }
                expect(Color.RED)
                main.onActivity { view.bindCover(oldKey, "fixture://cover/b") }
                inst.waitForIdleSync()
                assertEquals(listOf("a"), fetches.toList())
                expect(Color.RED)
                Log.i("Reliability", "Old key control: URL b reused red from URL a, fetches=$fetches")
                fetches.clear()

                main.onActivity { bind("a"); bind("a") }
                expect(Color.RED)
                main.onActivity { bind("slow") }
                assertTrue(start.await(5, TimeUnit.SECONDS))
                main.onActivity { bind("b") }
                expect(Color.BLUE)
                release.complete(Unit)
                assertTrue(finish.await(5, TimeUnit.SECONDS))
                Thread.sleep(240)
                expect(Color.BLUE)
                main.onActivity { bind("a") }
                expect(Color.RED)
                main.onActivity {
                    view.stopCover()
                    view.startCover(true)
                    view.stopCover()
                    view.clearImage()
                }
                Thread.sleep(200)
                main.onActivity { assertNull(view.drawable) }
                assertEquals(listOf("a", "slow", "b"), fetches.toList())
                Log.i("Reliability", "Coil same GID: red/slow/blue/late green/return red; fetches=$fetches; cancelled fling clear OK")
            }
        } finally {
            release.complete(Unit)
            testLoader.shutdown()
        }
    }
}
