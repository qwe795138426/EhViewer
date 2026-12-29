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
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.tabs.TabLayout
import com.hippo.easyrecyclerview.EasyRecyclerView
import com.hippo.easyrecyclerview.FastScroller
import com.hippo.easyrecyclerview.HandlerDrawable
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.client.getThumbKey
import com.hippo.ehviewer.client.thumbUrl
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.dao.HistoryInfo
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.ui.CommonOperations
import com.hippo.ehviewer.ui.GalleryActivity
import com.hippo.ehviewer.ui.dialog.SelectItemWithIconAdapter
import com.hippo.ehviewer.widget.SimpleRatingView
import com.hippo.scene.Announcer
import com.hippo.view.ViewTransition
import com.hippo.widget.LoadImageView
import com.hippo.widget.recyclerview.AutoStaggeredGridLayoutManager
import com.hippo.yorozuya.ViewUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.WeakHashMap
import rikka.core.res.resolveColor

private object FavouritePayload
private object ReadingPayload

class HistoryScene : ToolbarScene() {
    private data class Filter(val status: Int = 0, val term: String = "")
    private val filter = MutableStateFlow(Filter())
    private var mRecyclerView: EasyRecyclerView? = null
    private val mAdapter: HistoryAdapter by lazy {
        HistoryAdapter(object : DiffUtil.ItemCallback<HistoryInfo>() {
            override fun areItemsTheSame(oldItem: HistoryInfo, newItem: HistoryInfo): Boolean = oldItem.gid == newItem.gid

            private fun sameBook(a: HistoryInfo, b: HistoryInfo) =
                a.gid == b.gid && a.token == b.token && a.thumb == b.thumb && a.title == b.title &&
                    a.titleJpn == b.titleJpn && a.uploader == b.uploader && a.rating == b.rating &&
                    a.category == b.category && a.posted == b.posted && a.simpleLanguage == b.simpleLanguage

            private fun sameReading(a: HistoryInfo, b: HistoryInfo) =
                a.time == b.time && a.readPage == b.readPage && a.readTotal == b.readTotal

            override fun areContentsTheSame(oldItem: HistoryInfo, newItem: HistoryInfo): Boolean =
                sameReading(oldItem, newItem) && oldItem.favoriteSlot == newItem.favoriteSlot && sameBook(oldItem, newItem)

            override fun getChangePayload(oldItem: HistoryInfo, newItem: HistoryInfo): Any? = when {
                !sameBook(oldItem, newItem) -> null
                !sameReading(oldItem, newItem) -> ReadingPayload
                oldItem.favoriteSlot != newItem.favoriteSlot -> FavouritePayload
                else -> null
            }
        })
    }
    private val mDownloadManager = DownloadManager

    override fun getNavCheckedItem(): Int = R.id.nav_history

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        filter.value = Filter(savedInstanceState?.getInt("history_status") ?: 0, savedInstanceState?.getString("history_term").orEmpty())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("history_status", filter.value.status)
        outState.putString("history_term", filter.value.term)
    }

    override fun onCreateViewWithToolbar(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.scene_history, container, false)
        val content = ViewUtils.`$$`(view, R.id.content)
        val recyclerView = ViewUtils.`$$`(content, R.id.recycler_view) as EasyRecyclerView
        val mFastScroller = ViewUtils.`$$`(content, R.id.fast_scroller) as FastScroller
        val mTip = ViewUtils.`$$`(view, R.id.tip) as TextView
        val mViewTransition = ViewTransition(content, mTip)
        val drawable = ContextCompat.getDrawable(requireContext(), R.drawable.empty_history)
        drawable!!.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
        mTip.setCompoundDrawables(null, drawable, null, null)
        recyclerView.adapter = mAdapter
        viewLifecycleOwner.lifecycle.addObserver(DownloadBadgeObserver { gid ->
            // Paging positions may already refer to a new snapshot. Use the displayed identity.
            for (index in 0 until recyclerView.childCount) {
                val child = recyclerView.getChildAt(index)
                val holder = recyclerView.getChildViewHolder(child) as? HistoryHolder ?: continue
                if (gid == null || holder.boundGid == gid) holder.refreshDownloadBadge()
            }
        })
        viewLifecycleOwner.lifecycle.addObserver(FavouriteBadgeObserver { gid ->
            for (index in 0 until recyclerView.childCount) {
                val child = recyclerView.getChildAt(index)
                val holder = recyclerView.getChildViewHolder(child) as? HistoryHolder ?: continue
                if (gid == null || holder.boundGid == gid) holder.refreshFavouriteBadge()
            }
        })
        val layoutManager = AutoStaggeredGridLayoutManager(
            0,
            StaggeredGridLayoutManager.VERTICAL,
        )
        layoutManager.setColumnSize(Settings.detailSize)
        layoutManager.setStrategy(AutoStaggeredGridLayoutManager.STRATEGY_MIN_SIZE)
        recyclerView.layoutManager = layoutManager
        recyclerView.clipToPadding = false
        recyclerView.clipChildren = false
        val itemTouchHelper = ItemTouchHelper(HistoryItemTouchHelperCallback())
        itemTouchHelper.attachToRecyclerView(recyclerView)
        mFastScroller.attachToRecyclerView(recyclerView)
        mRecyclerView = recyclerView
        val handlerDrawable = HandlerDrawable()
        handlerDrawable.setColor(theme.resolveColor(R.attr.widgetColorThemeAccent))
        mFastScroller.setHandlerDrawable(handlerDrawable)
        viewLifecycleOwner.lifecycleScope.launch {
            var previous: Filter? = null
            filter.collectLatest { selected ->
                val prior = previous
                previous = selected
                if (prior != null && prior.term != selected.term && selected.term.isNotEmpty()) delay(160)
                mTip.setText(if (selected == Filter()) R.string.no_history else R.string.history_no_match)
                if (prior != null) recyclerView.scrollToPosition(0)
                Pager(PagingConfig(20, enablePlaceholders = false)) {
                    EhDB.historyLazyList(selected.status, selected.term)
                }.flow.collectLatest { mAdapter.submitData(it) }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            mAdapter.onPagesUpdatedFlow.collectLatest {
                if (mAdapter.itemCount == 0) {
                    mViewTransition.showView(1, true)
                } else {
                    mViewTransition.showView(0, true)
                }
            }
        }
        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setTitle(R.string.history)
        setNavigationIcon(R.drawable.ic_baseline_menu_24)
        val query = view.findViewById<EditText>(R.id.history_query)
        val clear = view.findViewById<View>(R.id.history_clear_query)
        val tabs = view.findViewById<TabLayout>(R.id.history_tabs)
        val deleteAll = view.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar).menu.findItem(R.id.action_clear_all)
        fun update() {
            clear.visibility = if (query.text.isEmpty()) View.INVISIBLE else View.VISIBLE
            filter.value = Filter(tabs.selectedTabPosition.coerceAtLeast(0), query.text.toString().trim())
            deleteAll.isVisible = filter.value == Filter()
        }
        query.setText(filter.value.term)
        query.setSelection(query.length())
        clear.setOnClickListener { query.text.clear() }
        androidx.appcompat.widget.TooltipCompat.setTooltipText(clear, clear.contentDescription)
        val labels = listOf(R.string.download_all, R.string.history_opened, R.string.history_reading, R.string.reading_finished)
        labels.forEachIndexed { index, label -> tabs.addTab(tabs.newTab().setText(label), index == filter.value.status) }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                hideSoftInput()
                update()
            }
            override fun onTabReselected(tab: TabLayout.Tab) { mRecyclerView?.scrollToPosition(0) }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
        })
        query.doAfterTextChanged { update() }
        update()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mRecyclerView?.stopScroll()
        mRecyclerView?.adapter = null
        mRecyclerView = null
    }

    @SuppressLint("RtlHardcoded")
    override fun onNavigationClick() {
        toggleDrawer(GravityCompat.START)
    }

    override fun getMenuResId(): Int = R.menu.scene_history

    private fun showClearAllDialog() {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.clear_all_history)
            .setPositiveButton(R.string.clear_all) { _: DialogInterface?, which: Int ->
                if (DialogInterface.BUTTON_POSITIVE != which) {
                    return@setPositiveButton
                }
                EhDB.history.clear()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        val id = item.itemId
        if (id == R.id.action_clear_all && filter.value == Filter()) {
            showClearAllDialog()
            return true
        }
        return false
    }

    fun onItemClick(view: View, gi: GalleryInfo): Boolean {
        val args = Bundle()
        args.putString(GalleryDetailScene.KEY_ACTION, GalleryDetailScene.ACTION_GALLERY_INFO)
        args.putParcelable(GalleryDetailScene.KEY_GALLERY_INFO, gi)
        val announcer = Announcer(GalleryDetailScene::class.java).setArgs(args)
        val thumb: View? = view.findViewById(R.id.thumb)
        thumb?.let { announcer.setTranHelper(EnterGalleryDetailTransaction(thumb)) }
        startScene(announcer)
        return true
    }

    fun onItemLongClick(gi: GalleryInfo): Boolean {
        val context = requireContext()
        val activity = mainActivity ?: return false
        val downloaded = mDownloadManager.getDownloadState(gi.gid) != DownloadInfo.STATE_INVALID
        val favourited = gi.favoriteSlot != -2
        val items = if (downloaded) {
            arrayOf<CharSequence>(
                context.getString(R.string.read),
                context.getString(R.string.delete_downloads),
                context.getString(if (favourited) R.string.remove_from_favourites else R.string.add_to_favourites),
                context.getString(R.string.delete),
                context.getString(R.string.download_move_dialog_title),
            )
        } else {
            arrayOf<CharSequence>(
                context.getString(R.string.read),
                context.getString(R.string.download),
                context.getString(if (favourited) R.string.remove_from_favourites else R.string.add_to_favourites),
                context.getString(R.string.delete),
            )
        }
        val icons = if (downloaded) {
            intArrayOf(
                R.drawable.v_book_open_x24,
                R.drawable.v_delete_x24,
                if (favourited) R.drawable.v_heart_broken_x24 else R.drawable.v_heart_x24,
                R.drawable.v_delete_x24,
                R.drawable.v_folder_move_x24,
            )
        } else {
            intArrayOf(
                R.drawable.v_book_open_x24,
                R.drawable.v_download_x24,
                if (favourited) R.drawable.v_heart_broken_x24 else R.drawable.v_heart_x24,
                R.drawable.v_delete_x24,
            )
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(EhUtils.getSuitableTitle(gi))
            .setAdapter(
                SelectItemWithIconAdapter(
                    context,
                    items,
                    icons,
                ),
            ) { _: DialogInterface?, which: Int ->
                when (which) {
                    0 -> {
                        val intent = Intent(activity, GalleryActivity::class.java)
                        intent.action = GalleryActivity.ACTION_EH
                        intent.putExtra(GalleryActivity.KEY_GALLERY_INFO, gi)
                        startActivity(intent)
                    }
                    1 -> if (downloaded) {
                        MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.download_remove_dialog_title)
                            .setMessage(
                                getString(
                                    R.string.download_remove_dialog_message,
                                    gi.title,
                                ),
                            )
                            .setPositiveButton(android.R.string.ok) { _: DialogInterface?, _: Int ->
                                // DownloadManager Actions
                                mDownloadManager.deleteDownload(
                                    gi.gid,
                                )
                            }
                            .show()
                    } else {
                        // CommonOperations Actions
                        CommonOperations.startDownload(activity, gi, false)
                    }
                    2 -> if (favourited) {
                        // CommonOperations Actions
                        CommonOperations.removeFromFavorites(
                            activity,
                            gi,
                            RemoveFromFavoriteListener(context, gi),
                        )
                    } else {
                        // CommonOperations Actions
                        CommonOperations.addToFavorites(
                            activity,
                            gi,
                            AddToFavoriteListener(context),
                            false,
                        )
                    }
                    3 -> EhDB.history.delete(gi.gid)
                    4 -> {
                        val labelRawList = mDownloadManager.labelList
                        val labelList: MutableList<String> = ArrayList(labelRawList.size + 1)
                        labelList.add(getString(R.string.default_download_label_name))
                        var i = 0
                        val n = labelRawList.size
                        while (i < n) {
                            labelRawList[i].label?.let { labelList.add(it) }
                            i++
                        }
                        val labels = labelList.toTypedArray()
                        val helper = MoveDialogHelper(labels, gi)
                        MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.download_move_dialog_title)
                            .setItems(labels, helper)
                            .show()
                    }
                }
            }.show()
        return true
    }

    private class AddToFavoriteListener(context: Context) : EhCallback<GalleryListScene?, Unit>(context) {
        override fun onSuccess(result: Unit) {
            showTip(R.string.add_to_favorite_success, LENGTH_SHORT)
        }

        override fun onFailure(e: Exception) {
            showTip(R.string.add_to_favorite_failure, LENGTH_LONG)
        }

        override fun onCancel() {}
    }

    private class RemoveFromFavoriteListener(context: Context, private val info: GalleryInfo) : EhCallback<GalleryListScene?, Unit>(context) {
        override fun onSuccess(result: Unit) {
            showTip(CommonOperations.removalSuccess(info), LENGTH_SHORT)
        }

        override fun onFailure(e: Exception) {
            showTip(CommonOperations.removalFailure(e), LENGTH_LONG)
        }

        override fun onCancel() {}
    }

    private class HistoryHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val mark: TextView = itemView.findViewById(R.id.reading_mark)
        val card: View = itemView.findViewById(R.id.card)
        val thumb: LoadImageView = itemView.findViewById(R.id.thumb)
        val title: TextView = itemView.findViewById(R.id.title)
        val uploader: TextView = itemView.findViewById(R.id.uploader)
        val rating: SimpleRatingView = itemView.findViewById(R.id.rating)
        val category: TextView = itemView.findViewById(R.id.category)
        val posted: TextView = itemView.findViewById(R.id.posted)
        val simpleLanguage: TextView = itemView.findViewById(R.id.simple_language)
        val pages: TextView = itemView.findViewById(R.id.pages)
        val downloaded: ImageView = itemView.findViewById(R.id.downloaded)
        val favourited: ImageView = itemView.findViewById(R.id.favourited)
        var boundGid: Long? = null
        var favouriteInfo: HistoryInfo? = null

        fun refreshFavouriteBadge() {
            val shown = (favouriteInfo?.favoriteSlot ?: -2) != -2
            if (favourited.isVisible != shown) favourited.isVisible = shown
        }

        fun refreshDownloadBadge() {
            val gid = boundGid
            val listed = gid != null && DownloadManager.containDownloadInfo(gid)
            if (downloaded.isVisible != listed) downloaded.isVisible = listed
        }
    }

    private inner class MoveDialogHelper(
        private val mLabels: Array<String>,
        private val mGi: GalleryInfo,
    ) : DialogInterface.OnClickListener {
        override fun onClick(dialog: DialogInterface, which: Int) {
            val downloadInfo = mDownloadManager.getDownloadInfo(mGi.gid) ?: return
            val label = if (which == 0) null else mLabels[which]
            // DownloadManager Actions
            mDownloadManager.changeLabel(listOf(downloadInfo), label)
        }
    }

    private inner class HistoryAdapter(diffCallback: DiffUtil.ItemCallback<HistoryInfo>) : PagingDataAdapter<HistoryInfo, HistoryHolder>(diffCallback) {
        private val mInflater: LayoutInflater = layoutInflater
        private val mListThumbWidth: Int
        private val mListThumbHeight: Int

        init {
            @SuppressLint("InflateParams")
            val calculator =
                mInflater.inflate(R.layout.item_gallery_list_thumb_height, null)
            ViewUtils.measureView(calculator, 1024, ViewGroup.LayoutParams.WRAP_CONTENT)
            mListThumbHeight = calculator.measuredHeight
            mListThumbWidth = mListThumbHeight * 2 / 3
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HistoryHolder {
            val holder = HistoryHolder(mInflater.inflate(R.layout.item_history, parent, false))
            val lp = holder.thumb.layoutParams
            lp.width = mListThumbWidth
            lp.height = mListThumbHeight
            holder.thumb.layoutParams = lp
            return holder
        }

        override fun onViewAttachedToWindow(holder: HistoryHolder) {
            holder.refreshFavouriteBadge()
            holder.refreshDownloadBadge()
            holder.thumb.startCover((mRecyclerView?.scrollState ?: RecyclerView.SCROLL_STATE_IDLE) != RecyclerView.SCROLL_STATE_IDLE)
        }

        override fun onViewDetachedFromWindow(holder: HistoryHolder) {
            holder.thumb.stopCover()
        }

        override fun onViewRecycled(holder: HistoryHolder) {
            holder.thumb.clearImage()
            holder.boundGid = null
            holder.favouriteInfo = null
            holder.refreshFavouriteBadge()
            holder.refreshDownloadBadge()
        }

        // Do not mutate Paging's snapshots while DiffUtil compares them in the background.
        // Rebinding the same snapshot before Room catches up must not undo a router event.
        private val displayed = WeakHashMap<HistoryInfo, HistoryInfo>()

        private fun bindFavourite(holder: HistoryHolder, row: HistoryInfo?) {
            holder.favouriteInfo = row?.let { source ->
                displayed.getOrPut(source) {
                    HistoryInfo(source).apply {
                        time = source.time
                        readPage = source.readPage
                        readTotal = source.readTotal
                        // Room stores only the slot, not its name from the confirmed event.
                        favoriteName = source.favoriteName ?: holder.favouriteInfo?.takeIf {
                            it.gid == gid && it.favoriteSlot == favoriteSlot && favoriteSlot >= 0
                        }?.favoriteName
                        EhApplication.favouriteStatusRouter.track(this)
                    }
                }
            }
            holder.refreshFavouriteBadge()
        }

        override fun onBindViewHolder(holder: HistoryHolder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it === FavouritePayload || it === ReadingPayload }) {
                val row = peek(position)
                if (row != null && holder.boundGid == row.gid) {
                    bindFavourite(holder, row)
                    if (ReadingPayload in payloads) {
                        holder.mark.bindReadingMark(com.hippo.ehviewer.dao.ReadingMark(row.gid, row.readPage, row.readTotal))
                    }
                    return
                }
            }
            super.onBindViewHolder(holder, position, payloads)
        }

        override fun onBindViewHolder(holder: HistoryHolder, position: Int) {
            val gi = getItem(position)
            holder.boundGid = gi?.gid
            holder.refreshDownloadBadge()
            bindFavourite(holder, gi)
            if (gi == null) return holder.thumb.clearImage()
            val flinging = (mRecyclerView?.scrollState ?: RecyclerView.SCROLL_STATE_IDLE) != RecyclerView.SCROLL_STATE_IDLE
            gi.thumbUrl.let { holder.thumb.bindCover(getThumbKey(gi.gid, it), it, flinging) }
            holder.mark.bindReadingMark(com.hippo.ehviewer.dao.ReadingMark(gi.gid, gi.readPage, gi.readTotal))
            holder.title.text = EhUtils.getSuitableTitle(gi)
            holder.uploader.text = gi.uploader?.let { getString(R.string.upload_credit, it) }
            holder.rating.rating = gi.rating
            holder.category.bindCategoryBadge(gi.category)
            holder.posted.text = gi.posted
            holder.pages.text = null
            holder.pages.visibility = View.GONE
            if (TextUtils.isEmpty(gi.simpleLanguage)) {
                holder.simpleLanguage.text = null
                holder.simpleLanguage.visibility = View.GONE
            } else {
                holder.simpleLanguage.text = gi.simpleLanguage
                holder.simpleLanguage.visibility = View.VISIBLE
            }
            // Update transition name
            ViewCompat.setTransitionName(
                holder.thumb,
                TransitionNameFactory.getThumbTransitionName(gi.gid),
            )
            holder.card.setOnClickListener { holder.favouriteInfo?.let { onItemClick(holder.itemView, it) } }
            holder.card.setOnLongClickListener { holder.favouriteInfo?.let { onItemLongClick(it) } ?: false }
        }
    }

    private inner class HistoryItemTouchHelperCallback : ItemTouchHelper.Callback() {
        override fun getMovementFlags(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
        ): Int = makeMovementFlags(0, ItemTouchHelper.LEFT)

        override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder): Float = 0.3f

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean = false

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
            val position = viewHolder.bindingAdapterPosition.takeIf { it in 0 until mAdapter.itemCount } ?: return
            val info = mAdapter.peek(position) ?: return
            EhDB.history.delete(info.gid)
        }
    }
}
