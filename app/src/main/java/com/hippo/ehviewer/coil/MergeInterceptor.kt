/*
 * Copyright 2023 Tarsin Norbin
 *
 * This file is part of EhViewer
 *
 * EhViewer is free software: you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * EhViewer is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with EhViewer.
 * If not, see <https://www.gnu.org/licenses/>.
 */
package com.hippo.ehviewer.coil

import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.hippo.ehviewer.client.isNormalPreviewKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

object MergeInterceptor : Interceptor {
    private val mutex = NamedMutex<String>()
    private class Flight(val source: Interceptor.Chain, val result: Deferred<ImageResult>, var users: Int = 0)
    private val covers = HashMap<Pair<String, String>, Flight>()

    private suspend fun cover(chain: Interceptor.Chain, key: Pair<String, String>): ImageResult {
        val context = currentCoroutineContext()
        context.ensureActive()
        // The transfer belongs to all subscribers, not to the first recycled view.
        val flight = synchronized(covers) {
            covers.getOrPut(key) {
                Flight(chain, CoroutineScope(context.minusKey(Job)).async(start = CoroutineStart.LAZY) { chain.proceed() })
            }.also { it.users++ }
        }
        val result = try {
            flight.result.await()
        } finally {
            val last = synchronized(covers) {
                if (--flight.users == 0) covers.remove(key) else null
            }
            last?.result?.cancel()
        }
        val source = flight.source
        if (source === chain) return result
        val request = chain.request
        return when (result) {
            is ErrorResult -> result.copy(request = request)
            is SuccessResult -> if (result.image.shareable && source.size == chain.size &&
                source.request.scale == request.scale && source.request.precision == request.precision
            ) {
                result.copy(request = request, dataSource = DataSource.MEMORY)
            } else {
                // Different sizes and animated images need Coil's own cache/decoder checks.
                chain.proceed()
            }
        }
    }

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val req = chain.request
        val cacheKey = req.memoryCacheKey
        val data = req.data
        if (cacheKey != null && cacheKey.startsWith("thumb:") && cacheKey == req.diskCacheKey && data is String) {
            return cover(chain, cacheKey to data)
        }
        val key = cacheKey?.takeIf { it.isNormalPreviewKey }
        return if (key != null) {
            val (result, suspended) = mutex.withLockNeedSuspend(key) { chain.proceed() }
            when (result) {
                is SuccessResult if (suspended) -> result.copy(dataSource = DataSource.MEMORY)
                else -> result
            }
        } else {
            chain.proceed()
        }
    }
}
