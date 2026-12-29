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

import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.dao.Filter
import java.util.Locale
import java.util.regex.Pattern

object EhFilter {
    private const val MODE_TITLE = 0
    const val MODE_UPLOADER = 1
    const val MODE_TAG = 2
    private const val MODE_TAG_NAMESPACE = 3
    const val MODE_COMMENTER = 4
    private const val MODE_COMMENT = 5
    // Only the parser or the local action queue initializes the rules. Never expose the live
    // lists to RecyclerView: a background insert/delete can race layout and adapter positions.
    private val groups by lazy {
        val result = List(6) { mutableListOf<Filter>() }
        for (filter in EhDB.allFilter) {
            val group = result.getOrNull(filter.mode) ?: continue
            group.add(normalize(filter))
        }
        result
    }
    private val mTitleFilterList get() = groups[MODE_TITLE]
    private val mUploaderFilterList get() = groups[MODE_UPLOADER]
    private val mTagFilterList get() = groups[MODE_TAG]
    private val mTagNamespaceFilterList get() = groups[MODE_TAG_NAMESPACE]
    private val mCommenterFilterList get() = groups[MODE_COMMENTER]
    private val mCommentFilterList get() = groups[MODE_COMMENT]

    private fun normalize(filter: Filter): Filter {
        if (filter.mode == MODE_TITLE || filter.mode == MODE_TAG || filter.mode == MODE_TAG_NAMESPACE) {
            return filter.copy(text = filter.text!!.lowercase(Locale.getDefault()))
        }
        return filter
    }

    @Synchronized
    fun snapshot(): List<List<Filter>> = groups.map { group -> group.map { it.copy() } }

    fun applyTranslation(filter: Filter): String? {
        var text = filter.text ?: return null
        if (EhTagDatabase.isInitialized()) {
            when (filter.mode) {
                MODE_TAG_NAMESPACE -> {
                    EhTagDatabase.getTranslation(tag = text)?.let {
                        text = "$text ($it)"
                    }
                }
                MODE_TAG -> {
                    val index = text.indexOf(':')
                    if (index > 0) {
                        EhTagDatabase.getTranslation(
                            EhTagDatabase.namespaceToPrefix(text.substring(0, index)),
                            text.substring(index + 1),
                        )?.let {
                            text = "$text ($it)"
                        }
                    }
                }
            }
        }
        return text
    }

    @Synchronized
    fun addFilter(filter: Filter): Boolean {
        val group = groups[filter.mode]
        filter.enable = true
        if (!EhDB.addFilter(filter)) return false
        group.add(normalize(filter))
        return true
    }

    @Synchronized
    fun triggerFilter(filter: Filter) {
        // Each tap toggles the latest committed value, even if several taps used the same row.
        val current = groups[filter.mode].single { it.id == filter.id }
        EhDB.triggerFilter(current)
    }

    @Synchronized
    fun deleteFilter(filter: Filter) {
        val group = groups[filter.mode]
        val current = group.single { it.id == filter.id }
        EhDB.deleteFilter(current)
        group.remove(current)
    }

    @Synchronized
    fun needTags(): Boolean = mTagFilterList.isNotEmpty() || mTagNamespaceFilterList.isNotEmpty()

    @Synchronized
    fun filterTitle(info: GalleryInfo?): Boolean {
        if (null == info) {
            return false
        }

        // Title
        val title = info.title
        val filters: List<Filter> = mTitleFilterList
        if (null != title && filters.isNotEmpty()) {
            var i = 0
            val n = filters.size
            while (i < n) {
                if (filters[i].enable!! &&
                    title.lowercase(Locale.getDefault()).contains(
                        filters[i].text!!,
                    )
                ) {
                    return false
                }
                i++
            }
        }
        return true
    }

    @Synchronized
    fun filterUploader(info: GalleryInfo?): Boolean {
        if (null == info) {
            return false
        }

        // Uploader
        val uploader = info.uploader
        val filters: List<Filter> = mUploaderFilterList
        if (null != uploader && filters.isNotEmpty()) {
            var i = 0
            val n = filters.size
            while (i < n) {
                if (filters[i].enable!! && uploader == filters[i].text) {
                    return false
                }
                i++
            }
        }
        return true
    }

    private fun matchTag(tag: String?, filter: String?): Boolean {
        if (null == tag || null == filter) {
            return false
        }
        val tagNamespace: String?
        val tagName: String
        val filterNamespace: String?
        val filterName: String
        var index = tag.indexOf(':')
        if (index < 0) {
            tagNamespace = null
            tagName = tag
        } else {
            tagNamespace = tag.substring(0, index)
            tagName = tag.substring(index + 1)
        }
        index = filter.indexOf(':')
        if (index < 0) {
            filterNamespace = null
            filterName = filter
        } else {
            filterNamespace = filter.substring(0, index)
            filterName = filter.substring(index + 1)
        }
        return if (null != tagNamespace &&
            null != filterNamespace &&
            tagNamespace != filterNamespace
        ) {
            false
        } else {
            tagName == filterName
        }
    }

    @Synchronized
    fun filterTag(info: GalleryInfo?): Boolean {
        if (null == info) {
            return false
        }

        // Tag
        val tags = info.simpleTags
        val filters: List<Filter> = mTagFilterList
        if (null != tags && filters.isNotEmpty()) {
            for (tag in tags) {
                var i = 0
                val n = filters.size
                while (i < n) {
                    if (filters[i].enable!! && matchTag(tag, filters[i].text)) {
                        return false
                    }
                    i++
                }
            }
        }
        return true
    }

    private fun matchTagNamespace(tag: String?, filter: String?): Boolean {
        if (null == tag || null == filter) {
            return false
        }
        val tagNamespace: String
        val index = tag.indexOf(':')
        return if (index >= 0) {
            tagNamespace = tag.substring(0, index)
            tagNamespace == filter
        } else {
            false
        }
    }

    @Synchronized
    fun filterTagNamespace(info: GalleryInfo?): Boolean {
        if (null == info) {
            return false
        }
        val tags = info.simpleTags
        val filters: List<Filter> = mTagNamespaceFilterList
        if (null != tags && filters.isNotEmpty()) {
            for (tag in tags) {
                var i = 0
                val n = filters.size
                while (i < n) {
                    if (filters[i].enable!! && matchTagNamespace(tag, filters[i].text)) {
                        return false
                    }
                    i++
                }
            }
        }
        return true
    }

    @Synchronized
    fun filterCommenter(commenter: String?): Boolean {
        if (null == commenter) {
            return false
        }
        val filters: List<Filter> = mCommenterFilterList
        if (filters.isNotEmpty()) {
            var i = 0
            val n = filters.size
            while (i < n) {
                if (filters[i].enable!! && commenter == filters[i].text) {
                    return false
                }
                i++
            }
        }
        return true
    }

    @Synchronized
    fun filterComment(comment: String?): Boolean {
        if (null == comment) {
            return false
        }
        val filters: List<Filter> = mCommentFilterList
        if (filters.isNotEmpty()) {
            var i = 0
            val n = filters.size
            while (i < n) {
                if (filters[i].enable!!) {
                    val p = Pattern.compile(filters[i].text!!)
                    val m = p.matcher(comment)
                    if (m.find()) return false
                }
                i++
            }
        }
        return true
    }
}
