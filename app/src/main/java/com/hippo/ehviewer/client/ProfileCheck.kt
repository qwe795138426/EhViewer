package com.hippo.ehviewer.client

import com.hippo.ehviewer.EhApplication.Companion.nonCacheOkHttpClient
import com.hippo.ehviewer.client.exception.NotLoggedInException
import com.hippo.ehviewer.client.parser.ForumsParser
import com.hippo.ehviewer.client.parser.ProfileParser
import com.hippo.network.StatusCodeException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.coroutines.executeAsync

/** A login attempt must not read, clear, or populate the active account's jar or HTTP cache. */
internal object ProfileCheck {
    private val origin = EhUrl.URL_FORUMS.toHttpUrl()

    suspend fun verifyAndCommit(
        client: OkHttpClient,
        verify: suspend (OkHttpClient) -> ProfileParser.Result,
        commit: suspend (ProfileParser.Result) -> Unit,
    ) {
        val profile = verify(client)
        if (profile.displayName.isNullOrBlank()) throw NotLoggedInException()
        currentCoroutineContext().ensureActive()
        commit(profile)
    }

    fun isolatedClient(candidates: List<Cookie>, base: OkHttpClient = nonCacheOkHttpClient): OkHttpClient {
        val pending = object : CookieJar {
            override fun loadForRequest(url: HttpUrl): List<Cookie> =
                if (sameOrigin(url)) candidates.filter { it.matches(url) } else emptyList()

            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
        }
        return base.newBuilder().apply {
            // The normal challenge interceptor uses the live WebView and cookie store.
            interceptors().clear()
            networkInterceptors().clear()
        }.cookieJar(pending).cache(null).followRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }

    private fun sameOrigin(url: HttpUrl) = url.scheme == origin.scheme && url.host == origin.host &&
        url.port == origin.port && url.username.isEmpty() && url.password.isEmpty()

    suspend fun verify(client: OkHttpClient, memberId: String): ProfileParser.Result {
        suspend fun read(url: HttpUrl, referer: String? = null): String {
            val request = EhRequestBuilder(url.toString(), referer).build()
            return client.newCall(request).executeAsync().use { response ->
                if (!response.isSuccessful) throw StatusCodeException(response.code)
                response.body.string()
            }
        }
        val profile = origin.resolve(ForumsParser.parse(read(origin))) ?: throw NotLoggedInException()
        if (!sameOrigin(profile) || profile.queryParameter("showuser") != memberId) throw NotLoggedInException()
        return ProfileParser.parse(read(profile, EhUrl.URL_FORUMS))
    }
}
