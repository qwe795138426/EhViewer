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
package com.hippo.ehviewer.client.parser

import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.ListUrlBuilder
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

object GalleryListUrlParser {
    private val hosts = setOf(EhUrl.DOMAIN_EX, EhUrl.DOMAIN_E, EhUrl.DOMAIN_LOFI)

    internal fun siteUrl(text: String): URI? {
        val url = try { URI(text) } catch (_: URISyntaxException) { return null }
        val port = when (url.scheme?.lowercase()) {
            "http" -> 80
            "https" -> 443
            else -> return null
        }
        return url.takeIf { it.host?.lowercase() in hosts && it.userInfo == null && (it.port == -1 || it.port == port) }
    }

    fun parse(urlStr: String): ListUrlBuilder? {
        val url = siteUrl(urlStr) ?: return null
        return try {
            val path = url.rawPath.removeSuffix("/")
            val query = url.rawQuery
            val builder = ListUrlBuilder()
            when {
                path == "/popular" -> builder.mode = ListUrlBuilder.MODE_WHATS_HOT
                path == "/toplist.php" -> {
                    val params = query.orEmpty().split('&').groupBy { it.substringBefore('=') }
                    val tl = params["tl"]?.singleOrNull()?.substringAfter('=')?.toIntOrNull() ?: return null
                    if (tl !in 11..15) return null
                    builder.mode = ListUrlBuilder.MODE_TOPLIST
                    builder.keyword = tl.toString()
                    params["p"]?.let {
                        val page = it.singleOrNull()?.substringAfter('=')?.toIntOrNull() ?: return null
                        if (page !in 0 until Int.MAX_VALUE) return null
                        builder.setJumpTo(page.toString())
                    }
                }
                path.startsWith("/uploader/") || path.startsWith("/tag/") -> {
                    val raw = path.substringAfter('/').substringAfter('/')
                    if ('/' in raw) return null
                    val name = URLDecoder.decode(raw, "UTF-8")
                    if (name.isBlank() || name == "." || name == ".." || '\uFFFD' in name || '\u0000' in name) return null
                    builder.setQuery(query)
                    builder.mode = if (path.startsWith("/tag/")) ListUrlBuilder.MODE_TAG else ListUrlBuilder.MODE_UPLOADER
                    builder.keyword = name
                }
                else -> {
                    builder.setQuery(query)
                    when (path) {
                        "" -> Unit
                        "/watched" -> builder.mode = ListUrlBuilder.MODE_SUBSCRIPTION
                        else -> builder.category = path.removePrefix("/").toIntOrNull()
                            ?.takeIf { it in 1..EhUtils.ALL_CATEGORY } ?: return null
                    }
                }
            }
            builder
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
