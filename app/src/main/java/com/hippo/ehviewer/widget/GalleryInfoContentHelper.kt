/*
 * Copyright 2019 Hippo Seven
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
package com.hippo.ehviewer.widget

import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.util.toLocalDateTime
import com.hippo.widget.ContentLayout.ContentHelper

abstract class GalleryInfoContentHelper : ContentHelper<GalleryInfo?>() {
    var jumpTo: String? = null

    override fun onAddData(data: List<GalleryInfo?>) {
        // ContentLayout restores the same row objects when its in-memory cache survives.
        val router = EhApplication.favouriteStatusRouter
        for (info in data) if (info != null) router.track(info)
    }

    fun goTo(time: Long, isNext: Boolean) {
        jumpTo = time.toLocalDateTime().date.toString()
        if (isNext) {
            goTo(mNext ?: "2", true)
        } else {
            goTo(mPrev, false)
        }
        jumpTo = null
    }
}
