package com.hippo.ehviewer.client

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hippo.ehviewer.client.parser.ProfileParser
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileCheckTest {
    @Test fun isolatedAttemptAndCommitBoundary() = runBlocking {
        // No live account, WebView, network or application cookie store.
        val live = object : CookieJar {
            override fun loadForRequest(url: HttpUrl): List<Cookie> = error("read live jar")
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = error("changed live jar")
        }
        val base = OkHttpClient.Builder().cookieJar(live).addInterceptor { error("live interceptor") }.build()
        val dummy = Cookie.Builder().name("fixture").value("synthetic").domain(EhUrl.DOMAIN_E).secure().build()
        val client = ProfileCheck.isolatedClient(listOf(dummy), base)
        assertNull(client.cache)
        assertFalse(client.followRedirects)
        assertTrue(client.interceptors.isEmpty())
        assertEquals(listOf(dummy), client.cookieJar.loadForRequest(EhUrl.URL_FORUMS.toHttpUrl()))
        assertTrue(client.cookieJar.loadForRequest(EhUrl.HOST_E.toHttpUrl()).isEmpty())
        client.cookieJar.saveFromResponse(EhUrl.URL_FORUMS.toHttpUrl(), listOf(dummy))
        assertTrue(base.cookieJar === live)
        var active = "original"
        suspend fun attempt(verify: suspend (OkHttpClient) -> ProfileParser.Result) {
            ProfileCheck.verifyAndCommit(client, verify) { active = it.displayName!! }
        }
        assertTrue(runCatching { attempt { throw IOException("offline") } }.isFailure)
        assertTrue(runCatching { attempt { ProfileParser.Result("", null) } }.isFailure)
        val pending = launch(start = CoroutineStart.UNDISPATCHED) { attempt { awaitCancellation() } }
        pending.cancelAndJoin()
        assertEquals("original", active)
        attempt { ProfileParser.Result("new profile", null) }
        assertEquals("new profile", active)
    }
}
