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
package com.hippo.ehviewer.ui.scene

import android.annotation.SuppressLint
import android.content.res.Resources
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.IntDef
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.hippo.easyrecyclerview.MarginItemDecoration
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.client.getThumbKey
import com.hippo.ehviewer.client.thumbUrl
import com.hippo.ehviewer.download.DownloadManager as downloadManager
import com.hippo.ehviewer.widget.TileThumb
import com.hippo.widget.recyclerview.AutoStaggeredGridLayoutManager

@SuppressLint("InflateParams")
internal abstract class GalleryAdapter(
    private val mInflater: LayoutInflater,
    private val mResources: Resources,
    private val mRecyclerView: RecyclerView,
    type: Int,
    showFavourited: Boolean,
) : RecyclerView.Adapter<GalleryHolder>() {
    private val mLayoutManager: AutoStaggeredGridLayoutManager =
        AutoStaggeredGridLayoutManager(0, StaggeredGridLayoutManager.VERTICAL)
    private val mPaddingTopSB: Int =
        mResources.getDimensionPixelOffset(R.dimen.gallery_padding_top_search_bar)
    private var showGridTitles = Settings.thumbShowTitle
    private val mShowFavourited: Boolean = showFavourited
    private var mListDecoration: MarginItemDecoration? = null
    private var mGirdDecoration: MarginItemDecoration? = null
    private var mType = TYPE_INVALID

    var type: Int
        get() = mType

        @SuppressLint("NotifyDataSetChanged")
        set(type) {
            if (type == mType) {
                return
            }
            mType = type
            val recyclerView = mRecyclerView
            when (type) {
                TYPE_LIST -> {
                    mLayoutManager.setColumnSize(Settings.detailSize)
                    mLayoutManager.setStrategy(AutoStaggeredGridLayoutManager.STRATEGY_MIN_SIZE)
                    if (null != mGirdDecoration) {
                        recyclerView.removeItemDecoration(mGirdDecoration!!)
                    }
                    if (null == mListDecoration) {
                        val interval =
                            mResources.getDimensionPixelOffset(R.dimen.gallery_list_interval)
                        val paddingH =
                            mResources.getDimensionPixelOffset(R.dimen.gallery_list_margin_h)
                        val paddingV =
                            mResources.getDimensionPixelOffset(R.dimen.gallery_list_margin_v)
                        mListDecoration =
                            MarginItemDecoration(interval, paddingH, paddingV, paddingH, paddingV)
                    }
                    recyclerView.addItemDecoration(mListDecoration!!)
                    recyclerView.alignGalleryEdges(mResources, mResources.getDimensionPixelOffset(R.dimen.gallery_list_interval))
                    notifyDataSetChanged()
                }
                TYPE_GRID -> {
                    mLayoutManager.setColumnSize(Settings.thumbSize)
                    mLayoutManager.setStrategy(AutoStaggeredGridLayoutManager.STRATEGY_SUITABLE_SIZE)
                    if (null != mListDecoration) {
                        recyclerView.removeItemDecoration(mListDecoration!!)
                    }
                    if (null == mGirdDecoration) {
                        val interval =
                            mResources.getDimensionPixelOffset(R.dimen.gallery_grid_interval)
                        val paddingH =
                            mResources.getDimensionPixelOffset(R.dimen.gallery_grid_margin_h)
                        val paddingV =
                            mResources.getDimensionPixelOffset(R.dimen.gallery_grid_margin_v)
                        mGirdDecoration =
                            MarginItemDecoration(interval, paddingH, paddingV, paddingH, paddingV)
                    }
                    recyclerView.addItemDecoration(mGirdDecoration!!)
                    recyclerView.alignGalleryEdges(mResources, mResources.getDimensionPixelOffset(R.dimen.gallery_grid_interval))
                    notifyDataSetChanged()
                }
            }
        }

    init {
        mRecyclerView.adapter = this
        mRecyclerView.layoutManager = mLayoutManager
        this.type = type
        adjustPaddings()
    }

    private fun adjustPaddings() {
        val recyclerView = mRecyclerView
        recyclerView.setPadding(
            recyclerView.paddingLeft,
            recyclerView.paddingTop + mPaddingTopSB,
            recyclerView.paddingRight,
            recyclerView.paddingBottom,
        )
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GalleryHolder {
        val layoutId = when (viewType) {
            TYPE_LIST -> R.layout.item_gallery_list
            TYPE_GRID -> R.layout.item_gallery_grid
            else -> throw IllegalStateException("Unexpected value: $viewType")
        }
        val holder = GalleryHolder(mInflater.inflate(layoutId, parent, false))

        when (viewType) {
            TYPE_LIST -> {
                holder.title.maxLines = if (Settings.listTitleSingleLine) 1 else 2
            }
            TYPE_GRID -> {
                holder.title.maxLines = 2
            }
        }
        holder.card.setOnClickListener {
            onItemClick(
                holder.itemView,
                holder.bindingAdapterPosition,
            )
        }
        holder.card.setOnLongClickListener {
            onItemLongClick(
                holder.itemView,
                holder.bindingAdapterPosition,
            )
        }
        return holder
    }

    abstract fun onItemClick(view: View, position: Int)
    abstract fun onItemLongClick(view: View, position: Int): Boolean
    override fun getItemViewType(position: Int): Int = mType

    abstract fun getDataAt(position: Int): GalleryInfo?

    val favouriteBadges: DefaultLifecycleObserver = FavouriteBadgeObserver { gid ->
        if (mType == TYPE_LIST && mShowFavourited) {
            for (index in 0 until mRecyclerView.childCount) {
                val child = mRecyclerView.getChildAt(index)
                val holder = mRecyclerView.getChildViewHolder(child) as? GalleryHolder ?: continue
                if (gid == null || holder.markGid == gid) holder.refreshFavouriteBadge()
            }
        }
    }

    val downloadBadges: DefaultLifecycleObserver = DownloadBadgeObserver { gid ->
        if (mType == TYPE_LIST) {
            for (index in 0 until mRecyclerView.childCount) {
                val child = mRecyclerView.getChildAt(index)
                val holder = mRecyclerView.getChildViewHolder(child) as? GalleryHolder ?: continue
                if (gid == null || holder.markGid == gid) holder.refreshDownloadBadge()
            }
        }
    }

    private val badges = ReadingBadges(mRecyclerView)
    val readingBadges: DefaultLifecycleObserver get() = badges

    @SuppressLint("NotifyDataSetChanged")
    fun refreshMarks() {
        if (showGridTitles != Settings.thumbShowTitle) {
            showGridTitles = Settings.thumbShowTitle
            if (mType == TYPE_GRID) notifyDataSetChanged()
        }
        badges.refresh()
    }

    private fun GalleryHolder.refreshDownloadBadge() {
        val icon = downloaded ?: return
        val gid = markGid
        val listed = gid != null && downloadManager.containDownloadInfo(gid)
        if (icon.isVisible != listed) icon.isVisible = listed
    }

    private fun GalleryHolder.refreshFavouriteBadge() {
        val icon = favourited ?: return
        val shown = favouriteInfo?.favoriteSlot in -1..10
        if (icon.isVisible != shown) icon.isVisible = shown
    }

    override fun onViewAttachedToWindow(holder: GalleryHolder) {
        // A cached row can return without a bind after its download was added or removed.
        holder.refreshDownloadBadge()
        holder.refreshFavouriteBadge()
        badges.bind(holder, true)
        holder.thumb.startCover(mRecyclerView.scrollState != RecyclerView.SCROLL_STATE_IDLE)
    }

    override fun onViewDetachedFromWindow(holder: GalleryHolder) {
        badges.bind(holder, false)
        holder.thumb.stopCover()
    }

    override fun onViewRecycled(holder: GalleryHolder) {
        holder.thumb.clearImage()
        holder.markGid = null
        holder.favouriteInfo = null
        holder.refreshFavouriteBadge()
        badges.bind(holder, false)
    }

    override fun onBindViewHolder(holder: GalleryHolder, position: Int) {
        val gi = getDataAt(position)
        holder.markGid = gi?.gid
        badges.bind(holder, holder.itemView.isAttachedToWindow)
        val details = gi?.takeIf { mType == TYPE_LIST || Settings.thumbShowTitle }
        holder.title.bindCardText(details?.let { EhUtils.getSuitableTitle(it) })
        holder.simpleLanguage.bindCardText(details?.simpleLanguage)
        holder.pages.bindCardText(
            if (details != null && details.pages > 0 && Settings.showGalleryPages) {
                mResources.getString(R.string.gallery_pages_short, details.pages)
            } else null,
        )
        holder.uploader?.bindCardText(
            details?.cardArtist?.let { mResources.getString(R.string.artist_credit, it) }
                ?: details?.cardUploader?.let { mResources.getString(R.string.upload_credit, it) },
        )
        holder.category.isVisible = details != null
        if (details != null) holder.category.bindCategoryBadge(details.category) else holder.category.text = null
        holder.rating.isVisible = details != null
        holder.rating.rating = details?.rating ?: 0f
        if (mType == TYPE_LIST) {
            holder.note!!.bindCardText(details?.favoriteNote)
            holder.posted!!.bindCardText(details?.posted)
            holder.favouriteInfo = if (mShowFavourited) details else null
            holder.refreshFavouriteBadge()
            holder.refreshDownloadBadge()
        } else {
            (holder.thumb as TileThumb).setThumbSize(gi?.thumbWidth ?: 0, gi?.thumbHeight ?: 0)
        }
        ViewCompat.setTransitionName(holder.thumb, gi?.let { TransitionNameFactory.getThumbTransitionName(it.gid) })
        gi ?: return holder.thumb.clearImage()
        val flinging = mRecyclerView.scrollState != RecyclerView.SCROLL_STATE_IDLE
        gi.thumbUrl.let { holder.thumb.bindCover(getThumbKey(gi.gid, it), it, flinging) }
    }

    private fun TextView.bindCardText(value: String?) {
        text = value
        isVisible = !value.isNullOrBlank()
    }

    @IntDef(TYPE_LIST, TYPE_GRID)
    @Retention(AnnotationRetention.SOURCE)
    annotation class Type
    companion object {
        const val TYPE_INVALID = -1
        const val TYPE_LIST = 0
        const val TYPE_GRID = 1
    }
}

internal val GalleryInfo.cardArtist: String?
    get() = simpleTags?.firstNotNullOfOrNull { tag ->
        if (tag.startsWith("artist:")) tag.substringAfter(':').trim().ifEmpty { null } else null
    }

internal val GalleryInfo.cardUploader: String?
    get() = uploader?.trim()?.takeUnless { disowned || it.isEmpty() || it == "(Disowned)" }
