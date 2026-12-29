package com.hippo.ehviewer.ui

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/** Confirmed actions survive view recreation. Serialize both the work and its UI acknowledgements. */
internal object LocalActions {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "LocalActions") }
    private val main = Handler(Looper.getMainLooper())

    fun <T> submit(work: () -> T, complete: (Result<T>) -> Unit) {
        worker.execute {
            val result = try {
                Result.success(work())
            } catch (e: Exception) {
                Result.failure(e)
            }
            main.post { complete(result) }
        }
    }
}
