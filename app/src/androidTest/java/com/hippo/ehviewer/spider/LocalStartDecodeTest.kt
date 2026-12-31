package com.hippo.ehviewer.spider

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.image.Image
import com.hippo.image.UniFileSource
import com.hippo.unifile.UniFile
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Real Android Image.decode/Coil boundary. No download manager, accounts or gallery needed. */
class LocalStartDecodeTest {
    @Test
    fun damagedStartThenRestoredAtSamePath() = runBlocking(Dispatchers.IO) {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File.createTempFile("synthetic-start-", ".png", cache)
        try {
            val bitmap = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888)
            val png = try {
                ByteArrayOutputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    it.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
            for (data in listOf(byteArrayOf(1), "not an image".toByteArray(), png.copyOf(33), png)) {
                file.writeBytes(data)
                var closes = 0
                val source = object : UniFileSource {
                    override val source = checkNotNull(UniFile.fromFile(file))
                    override fun close() { closes++ }
                }
                val result = Image.decode(source)
                try {
                    if (data === png) {
                        check(result != null && result.width > 0 && result.height > 0)
                    } else {
                        check(result == null)
                    }
                } finally {
                    result?.recycle()
                }
                check(closes == 1)
            }
        } finally {
            file.delete()
        }
    }
}
