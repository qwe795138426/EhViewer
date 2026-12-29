/*
 * Copyright (C) 2015 Hippo Seven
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
package com.hippo.ehviewer.client.data

import android.os.Parcelable
import android.text.TextUtils
import androidx.annotation.IntDef
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.dao.QuickSearch
import com.hippo.ehviewer.widget.AdvanceSearchTable
import com.hippo.network.UrlBuilder
import com.hippo.util.encodeUTF8
import com.hippo.yorozuya.StringUtils
import kotlinx.datetime.LocalDate
import java.net.URLDecoder
import kotlinx.parcelize.Parcelize

@Parcelize
data class ListUrlBuilder(
    @get:Mode @param:Mode
    var mode: Int = MODE_NORMAL,
    private var mPrev: String? = null,
    private var mNext: String? = null,
    private var mJumpTo: String? = null,
    var category: Int = EhUtils.NONE,
    private var mKeyword: String? = null,
    var hash: String? = null,
    var advanceSearch: Int = -1,
    var minRating: Int = -1,
    var pageFrom: Int = -1,
    var pageTo: Int = -1,
    var isShowExpunged: Boolean = false,
) : Parcelable {
    val supportsFilters: Boolean
        get() = mode == MODE_NORMAL || mode == MODE_SUBSCRIPTION

    val hasFilters: Boolean
        get() = supportsFilters && (category != EhUtils.NONE && category != EhUtils.ALL_CATEGORY ||
            advanceSearch > 0 || minRating > 0 || pageFrom > 0 || pageTo > 0)

    fun withKeyword(query: String): ListUrlBuilder {
        val result = if (supportsFilters) copy(mPrev = null, mNext = null, mJumpTo = null, hash = null) else ListUrlBuilder()
        result.keyword = query
        return result
    }

    fun reset() {
        mode = MODE_NORMAL
        mPrev = null
        mNext = null
        mJumpTo = null
        this.category = EhUtils.NONE
        mKeyword = null
        advanceSearch = -1
        minRating = -1
        pageFrom = -1
        pageTo = -1
        isShowExpunged = false
        hash = null
    }

    fun setIndex(index: String?, isNext: Boolean = true) {
        mNext = index?.takeIf { isNext }
        mPrev = index?.takeUnless { isNext }
    }

    fun setJumpTo(jumpTo: String?) {
        mJumpTo = jumpTo
    }

    var keyword: String?
        get() = if (MODE_UPLOADER == mode) "uploader:$mKeyword" else mKeyword
        set(keyword) {
            mKeyword = keyword
        }

    val index get() = mNext ?: mPrev
    val isNext get() = mPrev == null
    val seek get() = mJumpTo

    fun set(q: QuickSearch) {
        reset()
        mode = q.mode
        this.category = q.category
        mKeyword = q.keyword
        advanceSearch = q.advanceSearch
        minRating = q.minRating
        pageFrom = q.pageFrom
        pageTo = q.pageTo
        isShowExpunged = false
    }

    fun toQuickSearch(): QuickSearch {
        val q = QuickSearch()
        q.mode = mode
        q.category = this.category
        q.keyword = mKeyword
        q.advanceSearch = advanceSearch
        q.minRating = minRating
        q.pageFrom = pageFrom
        q.pageTo = pageTo
        return q
    }

    fun equalsQuickSearch(q: QuickSearch?): Boolean {
        if (null == q) {
            return false
        }
        if (q.mode != mode) {
            return false
        }
        if (q.category != this.category) {
            return false
        }
        if (!StringUtils.equals(q.keyword, mKeyword)) {
            return false
        }
        if (q.advanceSearch != advanceSearch) {
            return false
        }
        if (q.minRating != minRating) {
            return false
        }
        return if (q.pageFrom != pageFrom) {
            false
        } else {
            q.pageTo == pageTo
        }
    }

    /**
     * @param query xxx=yyy&mmm=nnn
     */
    fun setQuery(query: String?) {
        reset()
        if (TextUtils.isEmpty(query)) {
            return
        }
        val queries = StringUtils.split(query, '&')
        var category: Int? = null
        var keyword: String? = null
        var enableAdvanceSearch = false
        var advanceSearch = 0
        var enableMinRating = false
        var minRating = -1
        var enablePage = false
        var pageFrom = -1
        var pageTo = -1
        for (str in queries) {
            val index = str.indexOf('=')
            if (index < 0) {
                continue
            }
            val key = str.substring(0, index)
            val value = URLDecoder.decode(str.substring(index + 1), "UTF-8")
            require('\uFFFD' !in value && '\u0000' !in value)
            when (key) {
                "f_cats" -> {
                    val cats = value.toInt().also { require(it in 0..EhUtils.ALL_CATEGORY) }
                    category = (category ?: 0) or (cats.inv() and EhUtils.ALL_CATEGORY)
                }
                "f_doujinshi" -> if ("1" == value) {
                    category = (category ?: 0) or EhUtils.DOUJINSHI
                }
                "f_manga" -> if ("1" == value) {
                    category = (category ?: 0) or EhUtils.MANGA
                }
                "f_artistcg" -> if ("1" == value) {
                    category = (category ?: 0) or EhUtils.ARTIST_CG
                }
                "f_gamecg" -> if ("1" == value) {
                    category = (category ?: 0) or EhUtils.GAME_CG
                }
                "f_western" -> if ("1" == value) {
                    category = (category ?: 0) or EhUtils.WESTERN
                }
                "f_non-h" -> if ("1" == value) {
                    category = (category ?: 0) or EhUtils.NON_H
                }
                "f_imageset" -> if ("1" == value) {
                    category = (category ?: 0) or EhUtils.IMAGE_SET
                }
                "f_cosplay" -> if ("1" == value) {
                    category = (category ?: 0) or EhUtils.COSPLAY
                }
                "f_asianporn" -> if ("1" == value) {
                    category = (category ?: 0) or EhUtils.ASIAN_PORN
                }
                "f_misc" -> if ("1" == value) {
                    category = (category ?: 0) or EhUtils.MISC
                }
                "f_search" -> keyword = value
                "prev", "next" -> {
                    require(this.index == null && value.matches(Regex("[0-9]+(-[0-9]+)?")))
                    setIndex(value, key == "next")
                }
                "seek" -> {
                    require(seek == null)
                    setJumpTo(LocalDate.parse(value).toString())
                }
                "advsearch" -> if ("1" == value) {
                    enableAdvanceSearch = true
                }
                "f_sh" -> if ("on" == value) {
                    advanceSearch = advanceSearch or AdvanceSearchTable.SH
                }
                "f_sto" -> if ("on" == value) {
                    advanceSearch = advanceSearch or AdvanceSearchTable.STO
                }
                "f_sfl" -> if ("on" == value) {
                    advanceSearch = advanceSearch or AdvanceSearchTable.SFL
                }
                "f_sfu" -> if ("on" == value) {
                    advanceSearch = advanceSearch or AdvanceSearchTable.SFU
                }
                "f_sft" -> if ("on" == value) {
                    advanceSearch = advanceSearch or AdvanceSearchTable.SFT
                }
                "f_sr" -> if ("on" == value) {
                    enableMinRating = true
                }
                "f_srdd" -> minRating = if (value.isEmpty()) -1 else value.toInt()
                "f_sp" -> if ("on" == value) {
                    enablePage = true
                }
                "f_spf" -> pageFrom = if (value.isEmpty()) -1 else value.toInt()
                "f_spt" -> pageTo = if (value.isEmpty()) -1 else value.toInt()
                "f_shash" -> hash = value
            }
        }
        this.category = category ?: EhUtils.NONE
        mKeyword = keyword
        if (enableAdvanceSearch) {
            this.advanceSearch = advanceSearch
            if (enableMinRating) {
                this.minRating = minRating.also { require(it in 2..5) }
            } else {
                this.minRating = -1
            }
            if (enablePage) {
                require(pageFrom == -1 || pageFrom > 0)
                require(pageTo == -1 || pageTo > 0)
                require(pageTo == -1 || pageFrom <= pageTo)
                this.pageFrom = pageFrom
                this.pageTo = pageTo
            } else {
                this.pageFrom = -1
                this.pageTo = -1
            }
        } else {
            this.advanceSearch = -1
        }
    }

    fun build(): String = when (mode) {
        MODE_NORMAL, MODE_SUBSCRIPTION -> {
            val url: String = if (mode == MODE_NORMAL) {
                EhUrl.host
            } else {
                EhUrl.watchedUrl
            }
            val ub = UrlBuilder(url)
            if (this.category != EhUtils.NONE) {
                ub.addQuery("f_cats", category.inv() and EhUtils.ALL_CATEGORY)
            }
            // Search key
            mKeyword?.run {
                val keyword = trim { it <= ' ' }
                if (keyword.isNotEmpty()) {
                    ub.addQuery("f_search", encodeUTF8(this))
                }
            }
            hash?.let {
                ub.addQuery("f_shash", encodeUTF8(it))
            }
            mJumpTo?.let {
                ub.addQuery("seek", encodeUTF8(it))
            }
            mPrev?.let {
                ub.addQuery("prev", encodeUTF8(it))
            }
            mNext?.let {
                ub.addQuery("next", encodeUTF8(it))
            }
            // Advance search
            if (advanceSearch != -1) {
                ub.addQuery("advsearch", "1")
                if (advanceSearch and AdvanceSearchTable.SH != 0) ub.addQuery("f_sh", "on")
                if (advanceSearch and AdvanceSearchTable.STO != 0) ub.addQuery("f_sto", "on")
                if (advanceSearch and AdvanceSearchTable.SFL != 0) ub.addQuery("f_sfl", "on")
                if (advanceSearch and AdvanceSearchTable.SFU != 0) ub.addQuery("f_sfu", "on")
                if (advanceSearch and AdvanceSearchTable.SFT != 0) ub.addQuery("f_sft", "on")
                // Set min star
                if (minRating != -1) {
                    ub.addQuery("f_sr", "on")
                    ub.addQuery("f_srdd", minRating)
                }
                // Pages
                if (pageFrom != -1 || pageTo != -1) {
                    ub.addQuery("f_sp", "on")
                    ub.addQuery("f_spf", if (pageFrom != -1) pageFrom.toString() else "")
                    ub.addQuery("f_spt", if (pageTo != -1) pageTo.toString() else "")
                }
            }
            ub.build()
        }
        MODE_UPLOADER, MODE_TAG -> {
            val path = if (mode == MODE_TAG) "tag/" else "uploader/"
            val ub = UrlBuilder(EhUrl.host + path + encodeUTF8(mKeyword.orEmpty()))
            mPrev?.let { ub.addQuery("prev", encodeUTF8(it)) }
            mNext?.let { ub.addQuery("next", encodeUTF8(it)) }
            mJumpTo?.let { ub.addQuery("seek", encodeUTF8(it)) }
            ub.build()
        }
        MODE_WHATS_HOT -> EhUrl.popularUrl
        MODE_IMAGE_SEARCH -> {
            val ub = UrlBuilder(EhUrl.host)
            hash?.let {
                ub.addQuery("f_shash", encodeUTF8(it))
            }
            ub.build()
        }
        MODE_TOPLIST -> {
            val sb = StringBuilder(EhUrl.HOST_E)
            sb.append("toplist.php?tl=")
            mKeyword.orEmpty().let {
                sb.append(encodeUTF8(it))
            }
            mJumpTo?.let {
                sb.append("&p=").append(encodeUTF8(it))
            }
            sb.toString()
        }
        else -> throw IllegalStateException("Unexpected value: $mode")
    }

    @IntDef(
        MODE_NORMAL,
        MODE_UPLOADER,
        MODE_TAG,
        MODE_WHATS_HOT,
        MODE_IMAGE_SEARCH,
        MODE_SUBSCRIPTION,
        MODE_TOPLIST,
    )
    @Retention(AnnotationRetention.SOURCE)
    private annotation class Mode
    companion object {
        const val MODE_NORMAL = 0x0
        const val MODE_UPLOADER = 0x1
        const val MODE_TAG = 0x2
        const val MODE_WHATS_HOT = 0x3
        const val MODE_IMAGE_SEARCH = 0x4
        const val MODE_SUBSCRIPTION = 0x5
        const val MODE_TOPLIST = 0x6
    }
}
