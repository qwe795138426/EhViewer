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
package com.hippo.ehviewer.client

import android.util.Log
import com.hippo.ehviewer.AppConfig
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhApplication.Companion.application
import com.hippo.ehviewer.GetText
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.GalleryCommentList
import com.hippo.ehviewer.client.data.GalleryDetail
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.client.data.GalleryTagGroup
import com.hippo.ehviewer.client.data.PreviewSet
import com.hippo.ehviewer.client.exception.EhException
import com.hippo.ehviewer.client.exception.InsufficientFundsException
import com.hippo.ehviewer.client.exception.NotLoggedInException
import com.hippo.ehviewer.client.exception.ParseException
import com.hippo.ehviewer.client.parser.ArchiveParser
import com.hippo.ehviewer.client.parser.EventPaneParser
import com.hippo.ehviewer.client.parser.FavoritesParser
import com.hippo.ehviewer.client.parser.ForumsParser
import com.hippo.ehviewer.client.parser.GalleryApiParser
import com.hippo.ehviewer.client.parser.GalleryDetailParser
import com.hippo.ehviewer.client.parser.GalleryListParser
import com.hippo.ehviewer.client.parser.GalleryMultiPageViewerParser
import com.hippo.ehviewer.client.parser.GalleryNotAvailableParser
import com.hippo.ehviewer.client.parser.GalleryPageApiParser
import com.hippo.ehviewer.client.parser.GalleryPageParser
import com.hippo.ehviewer.client.parser.GalleryTokenApiParser
import com.hippo.ehviewer.client.parser.HomeParser
import com.hippo.ehviewer.client.parser.ProfileParser
import com.hippo.ehviewer.client.parser.RateGalleryParser
import com.hippo.ehviewer.client.parser.SignInParser
import com.hippo.ehviewer.client.parser.TorrentParser
import com.hippo.ehviewer.client.parser.UserConfigParser
import com.hippo.ehviewer.client.parser.VoteCommentParser
import com.hippo.ehviewer.client.parser.VoteTagParser
import com.hippo.network.StatusCodeException
import java.io.File
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.coroutines.executeAsync
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

private val okHttpClient = EhApplication.okHttpClient
private val MEDIA_TYPE_JSON: MediaType = "application/json; charset=utf-8".toMediaType()
private const val TAG = "EhEngine"
private const val MAX_REQUEST_SIZE = 25
private val MEDIA_TYPE_JPEG: MediaType = "image/jpeg".toMediaType()
private var sEhFilter = EhFilter

private fun rethrowExactly(code: Int, body: String, e: Throwable) {
    // Check sad panda (without panda)
    if (body.isEmpty()) {
        if (EhUtils.isExHentai) {
            throw EhException("Sad Panda\n(without panda)")
        } else {
            throw EhException("IP banned")
        }
    }

    // Check 503
    if (body.contains("Backend fetch failed")) {
        throw EhException("Error 503\nBackend fetch failed")
    }

    // Check Gallery Not Available
    if (body.contains("Gallery Not Available - ")) {
        val error = GalleryNotAvailableParser.parse(body)
        if (!error.isNullOrBlank()) {
            throw EhException(error)
        }
    }

    // Check bad response code
    if (code >= 400) {
        if (Settings.saveParseErrorBody && e is ParseException && body.isNotEmpty()) {
            AppConfig.saveParseErrorBody(e, body)
        }
        throw StatusCodeException(code)
    }

    if (e is ParseException) {
        if (!body.contains("<")) {
            throw EhException(body)
        } else {
            if (Settings.saveParseErrorBody) {
                AppConfig.saveParseErrorBody(e, body)
            }
            throw EhException(GetText.getString(R.string.error_parse_error), e)
        }
    }

    // We can't translate it, rethrow it anyway
    throw e
}

private suspend inline fun <T> Request.Builder.executeAndParsingWith(block: String.() -> T): T =
    executeAndParsingWith(false, block)

private suspend inline fun <T> Request.Builder.executeAndParsingWith(strict: Boolean, block: String.() -> T): T = okHttpClient.newCall(this.build()).executeAsync().use { response ->
    val body = response.body.string()
    if (strict && !response.isSuccessful) throw StatusCodeException(response.code)
    if (strict && body.isBlank()) throw EhException(R.string.error_parse_error)
    runCatching {
        block(body)
    }.onFailure {
        rethrowExactly(response.code, body, it)
    }.getOrThrow()
}

object EhEngine {
    suspend fun getOriginalImageUrl(url: String, referer: String?): String {
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer).build().executeNoRedirect {
            header("Location")?.apply {
                if (contains("bounce_login")) {
                    throw NotLoggedInException()
                }
            } ?: throw InsufficientFundsException()
        }
    }

    suspend fun signIn(username: String, password: String): String {
        val referer = "https://forums.e-hentai.org/index.php?act=Login&CODE=00"
        val builder = FormBody.Builder()
            .add("referer", referer)
            .add("b", "")
            .add("bt", "")
            .add("UserName", username)
            .add("PassWord", password)
            .add("CookieDate", "1")
        val url = EhUrl.API_SIGN_IN
        val origin = "https://forums.e-hentai.org"
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer, origin)
            .post(builder.build())
            .executeAndParsingWith(SignInParser::parse)
    }

    private suspend fun fillGalleryList(
        list: MutableList<GalleryInfo>,
        url: String,
        filter: Boolean,
    ) {
        // Filter title and uploader
        if (filter) {
            list.removeAll { !sEhFilter.filterTitle(it) || !sEhFilter.filterUploader(it) }
        }
        var hasTags = false
        var hasPages = false
        var hasRated = false
        for (gi in list) {
            if (gi.simpleTags != null) {
                hasTags = true
            }
            if (gi.pages != 0) {
                hasPages = true
            }
            if (gi.rated) {
                hasRated = true
            }
        }
        val needApi = filter && sEhFilter.needTags() && !hasTags || Settings.showGalleryPages && !hasPages || hasRated
        if (needApi) {
            fillGalleryListByApi(list, url)
        }

        // Filter tag
        if (filter) {
            // Thumbnail mode need filter uploader again
            list.removeAll {
                !sEhFilter.filterUploader(it) || !sEhFilter.filterTag(it) || !sEhFilter.filterTagNamespace(it)
            }
        }
    }

    suspend fun getGalleryList(url: String): GalleryListParser.Result {
        val referer = EhUrl.referer
        return EhRequestBuilder(url, referer).executeAndParsingWith(GalleryListParser::parse)
            .apply { fillGalleryList(galleryInfoList, url, true) }
    }

    suspend fun fillGalleryListByApi(
        galleryInfoList: List<GalleryInfo>,
        referer: String,
    ): List<GalleryInfo> {
        val requestItems: MutableList<GalleryInfo> = ArrayList(MAX_REQUEST_SIZE)
        var i = 0
        val size = galleryInfoList.size
        while (i < size) {
            requestItems.add(galleryInfoList[i])
            if (requestItems.size == MAX_REQUEST_SIZE || i == size - 1) {
                doFillGalleryListByApi(requestItems, referer)
                requestItems.clear()
            }
            i++
        }
        return galleryInfoList
    }

    private suspend fun doFillGalleryListByApi(
        galleryInfoList: List<GalleryInfo>,
        referer: String,
    ) {
        val json = JSONObject()
        json.put("method", "gdata")
        val ja = JSONArray()
        var i = 0
        val size = galleryInfoList.size
        while (i < size) {
            val gi = galleryInfoList[i]
            val g = JSONArray()
            g.put(gi.gid)
            g.put(gi.token)
            ja.put(g)
            i++
        }
        json.put("gidlist", ja)
        json.put("namespace", 1)
        val url = EhUrl.apiUrl
        val origin = EhUrl.origin
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer, origin)
            .post(json.toString().toRequestBody(MEDIA_TYPE_JSON))
            .executeAndParsingWith {
                GalleryApiParser.parse(this, galleryInfoList)
            }
    }

    suspend fun getGalleryDetail(url: String): GalleryDetail {
        val referer = EhUrl.referer
        return EhRequestBuilder(url, referer).executeAndParsingWith(strict = true) {
            EventPaneParser.parse(this)?.let {
                application.showEventPane(it)
            }
            GalleryDetailParser.parse(this)
        }
    }

    suspend fun getPreviewSet(url: String): Pair<PreviewSet, Int> {
        val referer = EhUrl.referer
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer).executeAndParsingWith {
            GalleryDetailParser.parsePreviewSet(this) to GalleryDetailParser.parsePreviewPages(this)
        }
    }

    @Throws(Throwable::class)
    suspend fun rateGallery(
        apiUid: Long,
        apiKey: String?,
        gid: Long,
        token: String?,
        rating: Float,
    ): RateGalleryParser.Result {
        if (apiUid < 0 || apiKey.isNullOrBlank() || token.isNullOrBlank()) throw EhException(R.string.error_please_login_first)
        val json = JSONObject()
        json.put("method", "rategallery")
        json.put("apiuid", apiUid)
        json.put("apikey", apiKey)
        json.put("gid", gid)
        json.put("token", token)
        json.put("rating", ceil((rating * 2).toDouble()).toInt())
        val requestBody: RequestBody = json.toString().toRequestBody(MEDIA_TYPE_JSON)
        val url = EhUrl.apiUrl
        val referer = EhUrl.getGalleryDetailUrl(gid, token)
        val origin = EhUrl.origin
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer, origin)
            .post(requestBody)
            .executeAndParsingWith(true, RateGalleryParser::parse)
    }

    internal suspend fun commentGallery(url: String?, submission: CommentSubmission): GalleryCommentList {
        val origin = EhUrl.origin
        if (url.isNullOrBlank()) throw EhException(R.string.error_invalid_url)
        return EhRequestBuilder(url, url, origin)
            .post(submission.form())
            .executeAndParsingWith(strict = true) {
                val document = Jsoup.parse(this)
                document.selectFirst("#chd + p")?.let { throw CommentRejected(it.text()) }
                val result = GalleryDetailParser.parseComments(document)
                if (!submission.confirmedBy(result)) throw EhException(R.string.comment_unconfirmed)
                result
            }
    }

    suspend fun getGalleryToken(
        gid: Long,
        gtoken: String?,
        page: Int,
    ): String {
        val json = JSONObject()
            .put("method", "gtoken")
            .put(
                "pagelist",
                JSONArray().put(
                    JSONArray().put(gid).put(gtoken).put(page + 1),
                ),
            )
        val requestBody: RequestBody = json.toString().toRequestBody(MEDIA_TYPE_JSON)
        val url = EhUrl.apiUrl
        val referer = EhUrl.referer
        val origin = EhUrl.origin
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer, origin)
            .post(requestBody)
            .executeAndParsingWith(GalleryTokenApiParser::parse)
    }

    suspend fun getFavorites(
        url: String,
        strict: Boolean = false,
    ): FavoritesParser.Result {
        val referer = EhUrl.referer
        return EhRequestBuilder(url, referer).executeAndParsingWith(strict, FavoritesParser::parse)
            .apply { fillGalleryList(galleryInfoList, url, false) }
    }

    /**
     * @param dstCat -1 for delete, 0 - 9 for cloud favorite, others throw Exception
     * @param note   max 250 characters
     */
    suspend fun addFavorites(
        gid: Long,
        token: String?,
        dstCat: Int,
        note: String?,
    ) {
        if (token.isNullOrBlank()) throw EhException(R.string.error_invalid_url)
        val catStr: String = when (dstCat) {
            -1 -> {
                "favdel"
            }
            in 0..9 -> {
                dstCat.toString()
            }
            else -> {
                throw EhException("Invalid dstCat: $dstCat")
            }
        }
        val builder = FormBody.Builder()
        builder.add("favcat", catStr)
        builder.add("favnote", note ?: "")
        // submit=Add+to+Favorites is not necessary, just use submit=Apply+Changes all the time
        builder.add("submit", "Apply Changes")
        builder.add("update", "1")
        val url = EhUrl.getAddFavorites(gid, token)
        val origin = EhUrl.origin
        EhRequestBuilder(url, url, origin)
            .post(builder.build())
            .executeAndParsingWith(strict = true) { Unit }
        val after = cloudSlot(gid, token) ?: throw EhException(R.string.error_parse_error)
        if (dstCat == -1 && after >= 0) throw FavoriteStillPresent()
        if (after != dstCat) throw EhException(R.string.error_parse_error)
    }

    private suspend fun cloudSlot(gid: Long, token: String): Int? {
        val url = EhUrl.getGalleryDetailUrl(gid, token)
        return EhRequestBuilder(url, EhUrl.referer)
            .header("Cache-Control", "no-cache")
            .executeAndParsingWith(strict = true) { GalleryDetailParser.cloudSlot(this, gid, token) }
    }

    internal class FavoriteStillPresent : EhException(R.string.remove_from_favorite_failure)

    internal suspend fun removeFavorite(gid: Long, token: String?, source: Int) {
        if (token.isNullOrBlank()) throw EhException(R.string.error_invalid_url)
        // After an interrupted write, retry only if the same cloud entry still exists.
        val before = cloudSlot(gid, token) ?: throw EhException(R.string.error_parse_error)
        if (before == -1) return
        if (source >= 0 && before != source) throw FavoriteStillPresent()
        currentCoroutineContext().ensureActive()
        addFavorites(gid, token, -1, null)
    }

    internal suspend fun moveFavorite(gid: Long, token: String, slot: Int): Boolean {
        // A previous POST may have succeeded before a timeout. Do not submit it again.
        val before = cloudSlot(gid, token) ?: return false
        if (before != slot) addFavorites(gid, token, slot, null)
        return true
    }

    internal data class CloudFavorite(val gid: Long, val token: String?, val source: Int)

    internal data class FavoriteChanges(val confirmed: Set<Long>, val failed: Set<Long>)

    // A POST returns just one page, possibly stale or filtered. Verify each GID against
    // an authenticated detail page, including before retrying an interrupted write.
    internal suspend fun modifyFavorites(
        url: String,
        selection: List<CloudFavorite>,
        dstCat: Int,
        canDelete: (Long) -> Boolean,
    ): FavoriteChanges {
        require(dstCat in -1..9)
        val confirmed = mutableSetOf<Long>()
        val failed = mutableSetOf<Long>()
        val pending = mutableMapOf<Long, String>()
        try {
            for ((gid, token, source) in selection.distinctBy { it.gid }) {
                currentCoroutineContext().ensureActive()
                if (token.isNullOrBlank()) continue
                val before = cloudSlot(gid, token) ?: continue
                when {
                    before == dstCat -> confirmed.add(gid)
                    before >= 0 && (source < 0 || before == source) -> pending[gid] = token
                }
            }
            if (dstCat == -1) pending.keys.removeAll { !canDelete(it) }
            if (pending.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                postFavorites(url, pending.keys, dstCat)
                for ((gid, token) in pending) {
                    currentCoroutineContext().ensureActive()
                    when (cloudSlot(gid, token)) {
                        dstCat -> confirmed.add(gid)
                        null -> Unit // Unknown. Keep the previous slot.
                        else -> failed.add(gid)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Stop on transport, authentication or quota errors. Never retry writes here.
            currentCoroutineContext().ensureActive()
        }
        return FavoriteChanges(confirmed, failed)
    }

    private suspend fun postFavorites(url: String, gidArray: Set<Long>, dstCat: Int) {
        val catStr: String = when (dstCat) {
            -1 -> {
                "delete"
            }
            in 0..9 -> {
                "fav$dstCat"
            }
            else -> {
                throw EhException("Invalid dstCat: $dstCat")
            }
        }
        val builder = FormBody.Builder()
        builder.add("ddact", catStr)
        for (gid in gidArray) {
            builder.add("modifygids[]", gid.toString())
        }
        builder.add("apply", "Apply")
        val origin = EhUrl.origin
        EhRequestBuilder(url, url, origin)
            .post(builder.build())
            .executeAndParsingWith(strict = true) { Unit }
    }

    suspend fun getTorrentList(
        url: String,
        gid: Long,
        token: String?,
    ): List<TorrentParser.Result> {
        val referer = EhUrl.getGalleryDetailUrl(gid, token)
        return EhRequestBuilder(url, referer).executeAndParsingWith(true, TorrentParser::parse)
    }

    suspend fun getArchiveList(
        url: String,
        gid: Long,
        token: String?,
    ): ArchiveParser.Result {
        val referer = EhUrl.getGalleryDetailUrl(gid, token)
        return EhRequestBuilder(url, referer).executeAndParsingWith(true, ArchiveParser::parse)
            .apply { if (archiveList.isNotEmpty() && funds == null) funds = getFunds() }
    }

    suspend fun downloadArchive(
        gid: Long,
        token: String?,
        res: String?,
        isHAtH: Boolean,
    ): String? {
        if (res.isNullOrEmpty()) {
            throw EhException("Invalid res: $res")
        }
        val builder = FormBody.Builder()
        if (isHAtH) {
            builder.add("hathdl_xres", res)
        } else {
            builder.add("dltype", res)
            if (res == "org") {
                builder.add("dlcheck", "Download Original Archive")
            } else {
                builder.add("dlcheck", "Download Resample Archive")
            }
        }
        val url = EhUrl.getDownloadArchive(gid, token)
        val referer = EhUrl.getGalleryDetailUrl(gid, token)
        val origin = EhUrl.origin
        val request = EhRequestBuilder(url, referer, origin)
            .post(builder.build())
        var result = request.executeAndParsingWith(true, ArchiveParser::parseArchiveUrl)
        if (!isHAtH) {
            if (result == null) {
                // Wait for the server to prepare archives
                delay(1000)
                result = request.executeAndParsingWith(true, ArchiveParser::parseArchiveUrl)
                if (result == null) {
                    throw EhException("Archive unavailable")
                }
            }
            return result
        }
        return null
    }

    private suspend fun getFunds(): HomeParser.Funds {
        val url = EhUrl.URL_FUNDS
        Log.d(TAG, url)
        return EhRequestBuilder(url).executeAndParsingWith(HomeParser::parseFunds)
    }

    private suspend fun getImageLimitsInternal(): HomeParser.Limits {
        val url = EhUrl.URL_HOME
        Log.d(TAG, url)
        return EhRequestBuilder(url).executeAndParsingWith(HomeParser::parse)
    }

    suspend fun getImageLimits(): HomeParser.Result = coroutineScope {
        val limitsDeferred = async {
            getImageLimitsInternal()
        }
        val fundsDeferred = async {
            getFunds()
        }
        HomeParser.Result(limitsDeferred.await(), fundsDeferred.await())
    }

    suspend fun resetImageLimits(unlock: Boolean = false): HomeParser.Limits {
        val builder = FormBody.Builder()
            .add("reset_imagelimit", if (unlock) "Unlock Quota" else "Reset Quota")
        val url = EhUrl.URL_HOME
        Log.d(TAG, url)
        return EhRequestBuilder(url)
            .post(builder.build())
            .executeAndParsingWith(HomeParser::parseResetLimits)
    }

    suspend fun getNews(parse: Boolean): String? {
        val url = EhUrl.URL_NEWS
        val referer = EhUrl.REFERER_E
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer).executeAndParsingWith {
            if (parse) EventPaneParser.parse(this) else null
        }
    }

    private suspend fun getProfileInternal(
        url: String,
        referer: String,
    ): ProfileParser.Result {
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer).executeAndParsingWith(ProfileParser::parse)
    }

    suspend fun getProfile(): ProfileParser.Result {
        val url = EhUrl.URL_FORUMS
        Log.d(TAG, url)
        return getProfileInternal(
            EhRequestBuilder(url).executeAndParsingWith(ForumsParser::parse),
            url,
        )
    }

    private suspend fun getUConfigInternal(url: String) {
        Log.d(TAG, url)
        EhRequestBuilder(url).executeAndParsingWith(UserConfigParser::parse)
    }

    suspend fun getUConfig(url: String = EhUrl.uConfigUrl) {
        runCatching {
            getUConfigInternal(url)
        }.onFailure {
            // It may get redirected when accessing ex for the first time
            if (url == EhUrl.URL_UCONFIG_EX) {
                Log.e("EhEngine", "Error", it)
                getUConfigInternal(url)
            } else {
                throw it
            }
        }
    }

    suspend fun voteComment(
        apiUid: Long,
        apiKey: String?,
        gid: Long,
        token: String?,
        commentId: Long,
        commentVote: Int,
    ): VoteCommentParser.Result {
        val json = JSONObject()
        json.put("method", "votecomment")
        json.put("apiuid", apiUid)
        json.put("apikey", apiKey)
        json.put("gid", gid)
        json.put("token", token)
        json.put("comment_id", commentId)
        json.put("comment_vote", commentVote)
        val requestBody: RequestBody = json.toString().toRequestBody(MEDIA_TYPE_JSON)
        val url = EhUrl.apiUrl
        val referer = EhUrl.referer
        val origin = EhUrl.origin
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer, origin)
            .post(requestBody)
            .executeAndParsingWith {
                VoteCommentParser.parse(this, commentVote)
            }
    }

    suspend fun voteTag(
        apiUid: Long,
        apiKey: String?,
        gid: Long,
        token: String?,
        tags: String?,
        vote: Int,
    ): Pair<String, Array<GalleryTagGroup>?> {
        val json = JSONObject()
        json.put("method", "taggallery")
        json.put("apiuid", apiUid)
        json.put("apikey", apiKey)
        json.put("gid", gid)
        json.put("token", token)
        json.put("tags", tags)
        json.put("vote", vote)
        val requestBody: RequestBody = json.toString().toRequestBody(MEDIA_TYPE_JSON)
        val url = EhUrl.apiUrl
        val referer = EhUrl.referer
        val origin = EhUrl.origin
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer, origin)
            .post(requestBody)
            .executeAndParsingWith(VoteTagParser::parse)
    }

    /**
     * @param image Must be jpeg
     */
    suspend fun imageSearch(
        image: File,
        uss: Boolean,
        osc: Boolean,
        se: Boolean,
    ): GalleryListParser.Result {
        val builder = MultipartBody.Builder()
        builder.setType(MultipartBody.FORM)
        builder.addPart(
            Headers.headersOf(
                "Content-Disposition",
                "form-data; name=\"sfile\"; filename=\"a.jpg\"",
            ),
            image.asRequestBody(MEDIA_TYPE_JPEG),
        )
        if (uss) {
            builder.addPart(
                Headers.headersOf("Content-Disposition", "form-data; name=\"fs_similar\""),
                "on".toRequestBody(),
            )
        }
        if (osc) {
            builder.addPart(
                Headers.headersOf("Content-Disposition", "form-data; name=\"fs_covers\""),
                "on".toRequestBody(),
            )
        }
        if (se) {
            builder.addPart(
                Headers.headersOf("Content-Disposition", "form-data; name=\"fs_exp\""),
                "on".toRequestBody(),
            )
        }
        builder.addPart(
            Headers.headersOf("Content-Disposition", "form-data; name=\"f_sfile\""),
            "File Search".toRequestBody(),
        )
        val url = EhUrl.imageSearchUrl
        val referer = EhUrl.referer
        val origin = EhUrl.origin
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer, origin)
            .post(builder.build())
            .executeAndParsingWith(GalleryListParser::parse)
            .apply { fillGalleryList(galleryInfoList, url, true) }
    }

    suspend fun getGalleryPage(
        url: String?,
        gid: Long,
        token: String?,
    ): GalleryPageParser.Result {
        val referer = EhUrl.getGalleryDetailUrl(gid, token)
        Log.d(TAG, url!!)
        return EhRequestBuilder(url, referer).executeAndParsingWith(GalleryPageParser::parse)
    }

    suspend fun getGalleryPageApi(
        gid: Long,
        index: Int,
        pToken: String?,
        showKey: String?,
        previousPToken: String?,
    ): GalleryPageApiParser.Result {
        val json = JSONObject()
        json.put("method", "showpage")
        json.put("gid", gid)
        json.put("page", index + 1)
        json.put("imgkey", pToken)
        json.put("showkey", showKey)
        val requestBody: RequestBody = json.toString().toRequestBody(MEDIA_TYPE_JSON)
        val url = EhUrl.apiUrl
        var referer: String? = null
        if (index > 0 && previousPToken != null) {
            referer = EhUrl.getPageUrl(gid, index - 1, previousPToken)
        }
        val origin = EhUrl.origin
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer, origin)
            .post(requestBody)
            .executeAndParsingWith(GalleryPageApiParser::parse)
    }

    suspend fun getPTokenFromMultiPageViewer(
        gid: Long,
        token: String?,
        sha1: Boolean = false,
    ): List<String> {
        val url = EhUrl.getGalleryMultiPageViewerUrl(gid, token!!, sha1)
        val referer = EhUrl.getGalleryDetailUrl(gid, token)
        val parser = if (sha1) GalleryMultiPageViewerParser::parseSha1 else GalleryMultiPageViewerParser::parsePToken
        Log.d(TAG, url)
        return EhRequestBuilder(url, referer).executeAndParsingWith(parser)
    }
}
