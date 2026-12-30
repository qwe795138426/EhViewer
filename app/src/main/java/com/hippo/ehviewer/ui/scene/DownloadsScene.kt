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
import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import com.hippo.ehviewer.widget.ReaderOption
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.util.size
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.OrientationHelper
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.hippo.app.CheckBoxDialogBuilder
import com.hippo.app.EditTextDialogBuilder
import com.hippo.easyrecyclerview.EasyRecyclerView
import com.hippo.easyrecyclerview.EasyRecyclerView.CustomChoiceListener
import com.hippo.easyrecyclerview.FastScroller
import com.hippo.easyrecyclerview.FastScroller.OnDragHandlerListener
import com.hippo.easyrecyclerview.HandlerDrawable
import com.hippo.easyrecyclerview.LinearDividerItemDecoration
import com.hippo.easyrecyclerview.MarginItemDecoration
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.getThumbKey
import com.hippo.ehviewer.client.thumbUrl
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.dao.DownloadLabel
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.DownloadManager.DownloadInfoListener
import com.hippo.ehviewer.download.DownloadService
import com.hippo.ehviewer.download.DownloadService.Companion.clear
import com.hippo.ehviewer.spider.DownloadInfoMagics.encodeMagicRequest
import com.hippo.ehviewer.spider.SpiderDen
import com.hippo.ehviewer.ui.GalleryActivity
import com.hippo.ehviewer.widget.SimpleRatingView
import com.hippo.scene.Announcer
import com.hippo.unifile.UniFile
import com.hippo.util.launchIO
import com.hippo.view.ViewTransition
import com.hippo.ehviewer.widget.BulkBar
import com.hippo.widget.LoadImageView
import com.hippo.widget.recyclerview.AutoStaggeredGridLayoutManager
import com.hippo.yorozuya.FileUtils
import com.hippo.yorozuya.LayoutUtils
import com.hippo.yorozuya.ObjectUtils
import com.hippo.yorozuya.ViewUtils
import com.hippo.yorozuya.collect.LongList
import kotlin.math.abs
import rikka.core.res.resolveColor

@SuppressLint("RtlHardcoded")
class DownloadsScene :
    ToolbarScene(),
    DownloadInfoListener,
    OnDragHandlerListener {
    private lateinit var mLabels: MutableList<String>
    private var mLabel: String? = null
    private var mList: MutableList<DownloadInfo>? = null
    private var mTip: TextView? = null
    private var mFastScroller: FastScroller? = null
    private var mRecyclerView: EasyRecyclerView? = null
    private var mViewTransition: ViewTransition? = null
    private var bulkBar: BulkBar? = null
    private var mAdapter: DownloadAdapter? = null
    private var mItemTouchHelper: ItemTouchHelper? = null
    private var mLayoutManager: AutoStaggeredGridLayoutManager? = null
    private var movingLabel = false
    private var mLabelAdapter: DownloadLabelAdapter? = null
    private var mLabelItemTouchHelper: ItemTouchHelper? = null
    private var mKeyword = ""
    private val choiceListener = DownloadChoiceListener()
    private val filtered get() = mType != -1 || mKeyword.isNotEmpty()
    private var mSort = Settings.defaultSortingMethod
    private var mType = -1
    private var mInitPosition = -1
    private var rowStates = mutableListOf<RowState>()
    private val rowByGid = HashMap<Long, Int>()
    private var activeLabel: DownloadLabel? = null
    private var labelCounts = emptyList<Int>()

    // DownloadManager mutates the same DownloadInfo instances before notifying listeners.
    private data class RowState(
        val state: Int, val legacy: Int, val finished: Int, val total: Int, val speed: Long, val draggable: Boolean,
    )

    private fun rowState(info: DownloadInfo) = RowState(
        info.state, info.legacy, info.finished, info.total, info.speed, mSort == 0 && !filtered,
    )

    override fun getNavCheckedItem(): Int = R.id.nav_downloads

    private fun initLabels() {
        val listLabel = DownloadManager.labelList
        mLabels = ArrayList(listLabel.size + LABEL_OFFSET)
        // Add "All" and "Default" label names
        mLabels.add(getString(R.string.download_all))
        mLabels.add(getString(R.string.default_download_label_name))
        listLabel.forEach {
            mLabels.add(it.label.orEmpty())
        }
        labelCounts = mLabels.mapIndexed { index, label ->
            when (index) {
                0 -> DownloadManager.allDownloadInfoList.size
                1 -> DownloadManager.defaultDownloadInfoList.size
                else -> DownloadManager.getLabelDownloadInfoList(label)?.size ?: 0
            }
        }
    }

    private fun handleArguments(args: Bundle?): Boolean {
        if (null == args) {
            return false
        }
        if (ACTION_CLEAR_DOWNLOAD_SERVICE == args.getString(KEY_ACTION)) {
            clear()
        }
        val gid = args.getLong(KEY_GID, -1L)
        if (-1L != gid) {
            DownloadManager.getDownloadInfo(gid)?.let {
                mRecyclerView?.outOfCustomChoiceMode()
                mKeyword = ""
                mType = -1
                mLabel = it.label
                view?.let(::bindFilters)
                updateForLabel()
                updateView()

                // Get position
                if (null != mList) {
                    val position = mList!!.indexOf(it)
                    if (position >= 0 && null != mRecyclerView) {
                        mRecyclerView!!.scrollToPosition(position)
                    } else {
                        mInitPosition = position
                    }
                }
                return true
            }
        }
        return false
    }

    override fun onNewArguments(args: Bundle) {
        handleArguments(args)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            onInit()
        } else {
            onRestore(savedInstanceState)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        mList = null
        rowStates.clear()
        rowByGid.clear()
    }

    private fun updateForLabel(keepShuffle: Boolean = false, preserveAnchor: Boolean = keepShuffle) {
        var list: MutableList<DownloadInfo>?
        if (mLabel == null) {
            list = DownloadManager.allDownloadInfoList
        } else if (mLabel == getString(R.string.default_download_label_name)) {
            list = DownloadManager.defaultDownloadInfoList
        } else {
            list = DownloadManager.getLabelDownloadInfoList(mLabel)
            if (list == null) {
                mLabel = null
                list = DownloadManager.allDownloadInfoList
            }
        }

        activeLabel = if (mLabel == null) null else DownloadManager.labelList.firstOrNull { it.label == mLabel }
        val order = if (mSort == 10 && keepShuffle) mList?.mapIndexed { i, info -> info.gid to i }?.toMap() else null
        // Keep the adapter's membership independent, including while the view is stopped.
        val next = if (!filtered && mSort == 0) {
            // Drag operations address the manager's date-sorted positions, including after pinning.
            list.sortByDescending { it.time }
            ArrayList(list)
        } else list.filterTo(ArrayList()) { matches(it) }
        if (mSort == 10) {
            if (order == null) next.shuffle()
            else next.sortBy { order[it.gid] ?: Int.MAX_VALUE }
        } else if (mSort == 0) {
            if (filtered) next.sortByDescending { it.time }
        } else {
            next.sortWith { o1, o2 ->
                val title1 = EhUtils.getSuitableTitle(o1)
                val title2 = EhUtils.getSuitableTitle(o2)
                when (mSort) {
                    1 -> o1.time.compareTo(o2.time)
                    2 -> title1.compareTo(title2, true)
                    3 -> title2.compareTo(title1, true)
                    4 -> getAuthor(title1).compareTo(getAuthor(title2), true)
                    5 -> getAuthor(title2).compareTo(getAuthor(title1), true)
                    6 -> getName(title1).compareTo(getName(title2), true)
                    7 -> getName(title2).compareTo(getName(title1), true)
                    8 -> o1.category.compareTo(o2.category)
                    9 -> o2.category.compareTo(o1.category)
                    else -> 0
                }
            }
        }

        replaceRows(next, preserveAnchor)
        updateTitle()
        Settings.putRecentDownloadLabel(mLabel)
    }

    private fun replaceRows(next: MutableList<DownloadInfo>, preserveAnchor: Boolean) {
        val old = mList.orEmpty()
        if (mList != null && old.size == next.size && old.indices.all { old[it] === next[it] }) {
            next.forEachIndexed(::updateState)
            return
        }
        val previous = rowStates
        val states = next.mapTo(ArrayList(next.size), ::rowState)
        val adapter = mAdapter
        val changes = if (adapter == null) null else DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = next.size
            override fun areItemsTheSame(i: Int, j: Int) = old[i].gid == next[j].gid
            override fun areContentsTheSame(i: Int, j: Int) = old[i] === next[j] && previous[i] == states[j]
            override fun getChangePayload(i: Int, j: Int): Any? = if (old[i] === next[j]) PAYLOAD_STATE else null
        })
        val anchor = if (preserveAnchor) captureAnchor(old, next) else null
        mList = next
        rowStates = states
        rowByGid.clear()
        next.forEachIndexed { index, info -> rowByGid[info.gid] = index }
        mRecyclerView?.let {
            it.reconcileCheckedIds()
            if (it.isInCustomChoice) bulkBar?.update(it.checkedItemCount)
        }
        if (adapter != null) changes?.dispatchUpdatesTo(adapter)
        if (anchor != null) mLayoutManager?.scrollToPositionWithOffset(anchor.first, anchor.second)
    }

    private fun captureAnchor(old: List<DownloadInfo>, next: List<DownloadInfo>): Pair<Int, Int>? {
        val recycler = mRecyclerView ?: return null
        val layout = mLayoutManager ?: return null
        if (recycler.childCount == 0 || next.isEmpty()) return null
        val axis = OrientationHelper.createVerticalHelper(layout)
        for (index in 0 until recycler.childCount) {
            val child = recycler.getChildAt(index)
            if (axis.getDecoratedEnd(child) <= axis.startAfterPadding) continue
            val offset = axis.getDecoratedStart(child) - axis.startAfterPadding
            val gid = recycler.getChildViewHolder(child).itemId
            val from = old.indexOfFirst { it.gid == gid }
            if (from < 0) continue
            if (from == 0 && offset >= 0) return null
            val target = next.indexOfFirst { it.gid == gid }
            if (target >= 0) return if (from == target) null else target to offset
        }
        return null
    }

    private fun updateState(index: Int, info: DownloadInfo) {
        val state = rowState(info)
        if (rowStates[index] == state) return
        rowStates[index] = state
        mAdapter?.notifyItemChanged(index, PAYLOAD_STATE)
    }

    private fun matches(info: DownloadInfo): Boolean = (mType == -1 || info.state == mType) &&
        (mKeyword.isEmpty() || info.title?.contains(mKeyword, true) == true ||
            info.titleJpn?.contains(mKeyword, true) == true || info.uploader?.contains(mKeyword, true) == true)

    private fun updateTitle() {
        setTitle(
            getString(
                R.string.scene_download_title,
                if (mLabel != null) mLabel else getString(R.string.download_all),
            ),
        )
    }

    private fun onInit() {
        if (!handleArguments(arguments)) {
            mLabel = Settings.recentDownloadLabel
            updateForLabel()
        }
    }

    private fun onRestore(savedInstanceState: Bundle) {
        mLabel = savedInstanceState.getString(KEY_LABEL)
        mType = savedInstanceState.getInt(KEY_STATE, -1)
        mKeyword = savedInstanceState.getString(KEY_QUERY).orEmpty()
        updateForLabel()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_LABEL, mLabel)
        outState.putInt(KEY_STATE, mType)
        outState.putString(KEY_QUERY, mKeyword)
    }

    override fun onCreateViewWithToolbar(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val view = inflater.inflate(R.layout.scene_download, container, false)
        viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                DownloadManager.addDownloadInfoListener(this@DownloadsScene)
                activeLabel?.let { label ->
                    mLabel = label.takeIf { DownloadManager.labelList.any { it === label } }?.label
                }
                onReload()
            }

            override fun onStop(owner: LifecycleOwner) {
                DownloadManager.removeDownloadInfoListener(this@DownloadsScene)
            }
        })
        bindFilters(view)
        val content = ViewUtils.`$$`(view, R.id.content)
        mRecyclerView = ViewUtils.`$$`(content, R.id.recycler_view) as EasyRecyclerView
        mFastScroller = ViewUtils.`$$`(content, R.id.fast_scroller) as FastScroller
        mTip = ViewUtils.`$$`(view, R.id.tip) as TextView
        mViewTransition = ViewTransition(content, mTip)
        val context = context
        val resources = context!!.resources
        val drawable = ContextCompat.getDrawable(requireContext(), R.drawable.empty_download)
        drawable!!.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
        mTip!!.setCompoundDrawables(null, drawable, null, null)
        mAdapter = DownloadAdapter()
        mAdapter!!.setHasStableIds(true)
        mRecyclerView!!.adapter = mAdapter
        mLayoutManager = AutoStaggeredGridLayoutManager(0, StaggeredGridLayoutManager.VERTICAL)
        mLayoutManager!!.setColumnSize(Settings.detailSize)
        mLayoutManager!!.setStrategy(AutoStaggeredGridLayoutManager.STRATEGY_MIN_SIZE)
        mRecyclerView!!.layoutManager = mLayoutManager
        mRecyclerView!!.clipToPadding = false
        mRecyclerView!!.clipChildren = false
        mRecyclerView!!.setChoiceMode(EasyRecyclerView.CHOICE_MODE_MULTIPLE_CUSTOM)
        mRecyclerView!!.setCustomCheckedListener(choiceListener)
        // Cancel change animation
        val itemAnimator = mRecyclerView!!.itemAnimator
        if (itemAnimator is SimpleItemAnimator) {
            itemAnimator.supportsChangeAnimations = false
        }
        val interval = resources.getDimensionPixelOffset(R.dimen.gallery_list_interval)
        val paddingH = resources.getDimensionPixelOffset(R.dimen.gallery_list_margin_h)
        val paddingV = resources.getDimensionPixelOffset(R.dimen.gallery_list_margin_v)
        val decoration = MarginItemDecoration(interval, paddingH, paddingV, paddingH, paddingV)
        mRecyclerView!!.addItemDecoration(decoration)
        mRecyclerView!!.alignGalleryEdges(resources, interval)
        if (mInitPosition >= 0) {
            mRecyclerView!!.scrollToPosition(mInitPosition)
            mInitPosition = -1
        }
        mItemTouchHelper = ItemTouchHelper(DownloadItemTouchHelperCallback())
        mItemTouchHelper!!.attachToRecyclerView(mRecyclerView)
        mFastScroller!!.attachToRecyclerView(mRecyclerView)
        val handlerDrawable = HandlerDrawable()
        handlerDrawable.setColor(theme.resolveColor(R.attr.widgetColorThemeAccent))
        mFastScroller!!.setHandlerDrawable(handlerDrawable)
        mFastScroller!!.setOnDragHandlerListener(this)
        bulkBar = view.findViewById<BulkBar>(R.id.bulk_bar).also {
            it.bind(mRecyclerView!!, downloads = true, ::runSelectionAction)
            addAboveSnackView(it)
        }
        updateView()
        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        updateTitle()
        setNavigationIcon(R.drawable.ic_baseline_menu_24)
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        mRecyclerView?.let {
            it.reconcileCheckedIds()
            if (it.isInCustomChoice) choiceListener.onIntoCustomChoice(it)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mRecyclerView?.stopScroll()
        mItemTouchHelper?.attachToRecyclerView(null)
        mItemTouchHelper = null
        mFastScroller = null
        bulkBar?.let { removeAboveSnackView(it) }
        bulkBar = null
        mRecyclerView = null
        mLabelAdapter = null
        mLabelItemTouchHelper = null
        mViewTransition = null
        mTip = null
        mAdapter = null
        mLayoutManager = null
    }

    override fun onNavigationClick() {
        toggleDrawer(GravityCompat.START)
    }

    override fun getMenuResId(): Int = R.menu.scene_download

    override fun onMenuItemClick(item: MenuItem): Boolean {
        // Skip when in choice mode
        val activity: Activity? = mainActivity
        if (null == activity || null == mRecyclerView || mRecyclerView!!.isInCustomChoice) {
            return false
        }
        when (item.itemId) {
            R.id.action_filter -> {
                showFilters()
                return true
            }
            R.id.action_start_all, R.id.action_stop_all, R.id.action_reset_reading_progress,
            R.id.action_start_all_reversed -> {
                confirmBatch(item.itemId)
                return true
            }
            R.id.action_open_download_labels -> {
                openDrawer(GravityCompat.END)
                return true
            }
            R.id.action_sort -> {
                MaterialAlertDialogBuilder(requireActivity())
                    .setSingleChoiceItems(
                        R.array.download_sort,
                        mSort,
                    ) { dialog: DialogInterface, which: Int ->
                        mSort = which
                        Settings.putDefaultSortingMethod(which)
                        dialog.dismiss()
                        updateForLabel(preserveAnchor = true)
                        updateView()
                    }
                    .show()
                return true
            }
            else -> return false
        }
    }

    private fun confirmBatch(action: Int) {
        val activity = mainActivity ?: return
        fun targets() = downloadTargets(action, DownloadManager.allDownloadInfoList, mList.orEmpty())
        val pending = targets()
        val message = when (action) {
            R.id.action_start_all -> R.string.download_global_start
            R.id.action_stop_all -> R.string.download_global_stop
            R.id.action_reset_reading_progress -> R.string.download_global_reset
            else -> R.string.download_reverse_results
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setMessage(getString(message, pending.size))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (mRecyclerView?.isInCustomChoice != false || pending != targets()) {
                    showTip(R.string.download_selection_changed, LENGTH_SHORT)
                    return@setPositiveButton
                }
                when (action) {
                    R.id.action_stop_all -> DownloadManager.stopAllDownload()
                    R.id.action_reset_reading_progress -> DownloadManager.resetAllReadingProgress()
                    else -> {
                        val ids = LongList()
                        pending.forEach { ids.add(it.gid) }
                        val intent = Intent(activity, DownloadService::class.java)
                            .setAction(DownloadService.ACTION_START_RANGE)
                            .putExtra(DownloadService.KEY_SKIP_FINISHED, true)
                            .putExtra(DownloadService.KEY_GID_LIST, ids)
                        ContextCompat.startForegroundService(activity, intent)
                    }
                }
            }.show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = pending.isNotEmpty()
    }

    private fun bindFilters(root: View) {
        root.findViewById<View>(R.id.active_filters).visibility = if (filtered) View.VISIBLE else View.GONE
        val summary = root.findViewById<TextView>(R.id.filter_summary)
        val status = resources.getStringArray(R.array.download_state)[mType + 1]
        summary.text = listOf(status, mKeyword).filter { it.isNotEmpty() }.joinToString(" · ")
        summary.setOnClickListener { showFilters() }
        root.findViewById<View>(R.id.clear_filters).setOnClickListener { applyFilters(-1, "") }
    }

    private fun applyFilters(state: Int, query: String) {
        val root = view ?: return
        if (mRecyclerView?.isInCustomChoice != false || state == mType && query == mKeyword) return
        mType = state
        mKeyword = query
        bindFilters(root)
        updateForLabel()
        updateView()
        mRecyclerView?.scrollToPosition(0)
    }

    private fun showFilters() {
        if (mRecyclerView?.isInCustomChoice != false) return
        val builder = MaterialAlertDialogBuilder(requireContext())
        val form = LayoutInflater.from(builder.context).inflate(R.layout.dialog_download_filter, null)
        val query = form.findViewById<EditText>(R.id.download_query)
        val state = form.findViewById<ReaderOption>(R.id.download_status)
        query.setText(mKeyword)
        query.setSelection(query.length())
        state.bind(R.array.download_state, mType + 1)
        val dialog = builder.setTitle(R.string.download_filter)
            .setView(form)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.apply) { _, _ ->
                applyFilters(state.selection - 1, query.text.toString().trim())
            }.show()
        query.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        }
    }

    fun updateView() {
        mTip?.setText(if (filtered) R.string.downloads_no_match else R.string.no_download_info)
        if (mList.isNullOrEmpty()) {
            mViewTransition?.showView(1)
        } else {
            mViewTransition?.showView(0)
        }
    }

    override fun onCreateDrawerView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val view = inflater.inflate(R.layout.drawer_list_rv, container, false)
        val toolbar = view.findViewById<Toolbar>(R.id.toolbar)
        toolbar.setTitle(R.string.download_labels)
        toolbar.inflateMenu(R.menu.drawer_download)
        toolbar.setOnMenuItemClickListener { item: MenuItem ->
            val id = item.itemId
            if (id == R.id.action_add) {
                val builder =
                    EditTextDialogBuilder(requireContext(), null, getString(R.string.download_labels))
                builder.setTitle(R.string.new_label_title)
                builder.setPositiveButton(android.R.string.ok, null)
                val dialog = builder.show()
                NewLabelDialogHelper(builder, dialog)
                return@setOnMenuItemClickListener true
            } else if (id == R.id.action_default_download_label) {
                val list = DownloadManager.labelList
                val items = arrayOfNulls<String>(list.size + 2)
                items[0] = getString(R.string.let_me_select)
                items[1] = getString(R.string.default_download_label_name)
                var i = 0
                val n = list.size
                while (i < n) {
                    items[i + 2] = list[i].label
                    i++
                }
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.default_download_label)
                    .setItems(items) { _: DialogInterface?, which: Int ->
                        if (which == 0) {
                            Settings.putHasDefaultDownloadLabel(false)
                        } else {
                            Settings.putHasDefaultDownloadLabel(true)
                            val label: String? = if (which == 1) {
                                null
                            } else {
                                items[which]
                            }
                            Settings.putDefaultDownloadLabel(label)
                        }
                    }.show()
                return@setOnMenuItemClickListener true
            }
            false
        }
        initLabels()
        mLabelAdapter = DownloadLabelAdapter(inflater)
        val recyclerView = view.findViewById<EasyRecyclerView>(R.id.recycler_view_drawer)
        recyclerView.layoutManager = LinearLayoutManager(context)
        val decoration = LinearDividerItemDecoration(
            LinearDividerItemDecoration.VERTICAL,
            theme.resolveColor(R.attr.dividerColor),
            LayoutUtils.dp2pix(context, 1f),
        )
        decoration.setShowLastDivider(true)
        mLabelItemTouchHelper = ItemTouchHelper(DownloadLabelItemTouchHelperCallback())
        mLabelItemTouchHelper!!.attachToRecyclerView(recyclerView)
        recyclerView.adapter = mLabelAdapter
        return view
    }

    override fun onBackPressed() {
        if (mRecyclerView != null && mRecyclerView!!.isInCustomChoice) {
            mRecyclerView!!.outOfCustomChoiceMode()
        } else {
            super.onBackPressed()
        }
    }

    override fun onStartDragHandler() {
        // Lock right drawer
        setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.END)
    }

    override fun onEndDragHandler() {
        // Restore right drawer
        if (null != mRecyclerView && !mRecyclerView!!.isInCustomChoice) {
            setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.END)
        }
    }

    private fun runSelectionAction(action: Int) {
        val context = context
        val activity = mainActivity
        val recyclerView = mRecyclerView
        if (null == context || null == activity || null == recyclerView) {
            return
        }
        if (!recyclerView.isInCustomChoice || recyclerView.checkedItemCount == 0) return
        val list = mList ?: return
        val selected = recyclerView.checkedItemPositions ?: return
        val downloadInfoList = ArrayList<DownloadInfo>(recyclerView.checkedItemCount)
        val gidList = LongList()
        for (i in 0 until selected.size) {
            if (!selected.valueAt(i)) continue
            val info = list.getOrNull(selected.keyAt(i)) ?: return
            if (DownloadManager.getDownloadInfo(info.gid) !== info) return
            downloadInfoList.add(info)
            gidList.add(info.gid)
        }
        if (downloadInfoList.size != recyclerView.checkedItemCount) return
        when (action) {
            R.id.bulk_pin -> {
                val pinList = downloadInfoList.reversed()
                val nowTimeStamp = System.currentTimeMillis()
                for (i in pinList.indices) {
                    pinList[i].time = nowTimeStamp + i
                    // DB Actions
                    EhDB.putDownloadInfo(pinList[i])
                }
                recyclerView.outOfCustomChoiceMode()
                updateForLabel(preserveAnchor = true)
            }
            R.id.bulk_start -> {
                val intent = Intent(activity, DownloadService::class.java)
                intent.action = DownloadService.ACTION_START_RANGE
                intent.putExtra(DownloadService.KEY_GID_LIST, gidList)
                ContextCompat.startForegroundService(activity, intent)
                // Cancel check mode
                recyclerView.outOfCustomChoiceMode()
            }
            R.id.bulk_pause -> {
                // DownloadManager Actions
                DownloadManager.stopRangeDownload(gidList)
                // Cancel check mode
                recyclerView.outOfCustomChoiceMode()
            }
            R.id.bulk_remove -> {
                val builder = CheckBoxDialogBuilder(
                    context,
                    getString(R.string.download_remove_dialog_message_2, gidList.size),
                    getString(R.string.download_remove_dialog_check_text),
                    Settings.removeImageFiles,
                )
                val helper = DeleteRangeDialogHelper(
                    downloadInfoList,
                    gidList,
                    builder,
                )
                builder.setTitle(R.string.download_remove_dialog_title)
                    .setPositiveButton(android.R.string.ok, helper)
                    .show()
            }
            R.id.bulk_move -> {
                val labelRawList = DownloadManager.labelList
                val labelList: MutableList<String> = ArrayList(labelRawList.size + 1)
                labelList.add(getString(R.string.default_download_label_name))
                labelRawList.forEach {
                    labelList.add(it.label.orEmpty())
                }
                val labels = labelList.toTypedArray()
                val helper = MoveDialogHelper(labels, downloadInfoList)
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.download_move_dialog_title)
                    .setItems(labels, helper)
                    .show()
            }
        }
    }

    override fun onAdd(info: DownloadInfo, list: List<DownloadInfo>, position: Int) {
        onReload()
    }

    override fun onUpdate(info: DownloadInfo, list: List<DownloadInfo>) {
        val rows = mList ?: return
        val index = rowByGid[info.gid] ?: -1
        val inGroup = when (mLabel) {
            null -> true
            getString(R.string.default_download_label_name) -> info.label == null
            else -> mLabel == info.label
        }
        if ((index >= 0) != (inGroup && matches(info)) || (index >= 0 && rows[index] !== info)) {
            onReload()
        } else if (index >= 0) {
            updateState(index, info)
        }
    }

    override fun onUpdateAll() {
        if (mType == -1) mList?.forEachIndexed(::updateState) else onReload()
    }

    override fun onReload() {
        updateForLabel(keepShuffle = true)
        updateView()
        onUpdateLabels()
    }

    override fun onChange() = onReload()

    override fun onRenameLabel(from: String, to: String) {
        onUpdateLabels()
        if (!ObjectUtils.equal(mLabel, from)) {
            return
        }
        mLabel = to
        updateForLabel(keepShuffle = true)
        updateView()
    }

    override fun onRemove(info: DownloadInfo, list: List<DownloadInfo>, position: Int) {
        onReload()
    }

    override fun onUpdateLabels() {
        val adapter = mLabelAdapter ?: return
        if (movingLabel) return
        val previous = mLabels
        val counts = labelCounts
        initLabels()
        val common = minOf(previous.size, mLabels.size)
        if (previous.size > common) adapter.notifyItemRangeRemoved(common, previous.size - common)
        if (mLabels.size > common) adapter.notifyItemRangeInserted(common, mLabels.size - common)
        for (index in 0 until common) {
            if (previous[index] != mLabels[index] || counts[index] != labelCounts[index]) {
                adapter.notifyItemChanged(index)
            }
        }
    }

    private fun bindForState(holder: DownloadHolder, info: DownloadInfo) {
        val context = context ?: return
        holder.updateActions(mRecyclerView?.isInCustomChoice == true)
        when (info.state) {
            DownloadInfo.STATE_NONE -> bindState(
                holder,
                info,
                context.getString(R.string.download_state_none),
            )
            DownloadInfo.STATE_WAIT -> bindState(
                holder,
                info,
                context.getString(R.string.download_state_wait),
            )
            DownloadInfo.STATE_DOWNLOAD -> bindProgress(holder, info)
            DownloadInfo.STATE_FAILED -> {
                val text: String = if (info.legacy <= 0) {
                    context.getString(R.string.download_state_failed)
                } else {
                    context.getString(R.string.download_state_failed_2, info.legacy)
                }
                bindState(holder, info, text)
            }
            DownloadInfo.STATE_FINISH -> bindState(
                holder,
                info,
                context.getString(R.string.download_state_finish),
            )
        }
    }

    private fun bindState(holder: DownloadHolder, info: DownloadInfo, state: String) {
        holder.uploader.visibility = View.VISIBLE
        holder.rating.visibility = View.VISIBLE
        holder.category.visibility = View.VISIBLE
        holder.state.visibility = View.VISIBLE
        holder.progressBar.visibility = View.GONE
        holder.percent.visibility = View.GONE
        holder.speed.visibility = View.GONE
        if (info.state == DownloadInfo.STATE_WAIT || info.state == DownloadInfo.STATE_DOWNLOAD) {
            holder.start.visibility = View.GONE
            holder.stop.visibility = View.VISIBLE
        } else {
            holder.start.visibility = View.VISIBLE
            holder.stop.visibility = View.GONE
        }
        holder.state.text = state
    }

    @SuppressLint("SetTextI18n")
    private fun bindProgress(holder: DownloadHolder, info: DownloadInfo) {
        holder.uploader.visibility = View.GONE
        holder.rating.visibility = View.GONE
        holder.category.visibility = View.GONE
        holder.state.visibility = View.GONE
        holder.progressBar.visibility = View.VISIBLE
        holder.percent.visibility = View.VISIBLE
        holder.speed.visibility = View.VISIBLE
        if (info.state == DownloadInfo.STATE_WAIT || info.state == DownloadInfo.STATE_DOWNLOAD) {
            holder.start.visibility = View.GONE
            holder.stop.visibility = View.VISIBLE
        } else {
            holder.start.visibility = View.VISIBLE
            holder.stop.visibility = View.GONE
        }
        if (info.total <= 0 || info.finished < 0) {
            holder.percent.text = null
            holder.progressBar.isIndeterminate = true
        } else {
            holder.percent.text = info.finished.toString() + "/" + info.total
            holder.progressBar.isIndeterminate = false
            holder.progressBar.max = info.total
            holder.progressBar.progress = info.finished
        }
        var speed = info.speed
        if (speed < 0) {
            speed = 0
        }
        holder.speed.text = FileUtils.humanReadableByteCount(speed, false) + "/S"
    }

    @SuppressLint("ClickableViewAccessibility")
    private inner class DownloadLabelHolder(
        itemView: View,
    ) : RecyclerView.ViewHolder(itemView),
        View.OnTouchListener {
        val label: TextView = ViewUtils.`$$`(itemView, R.id.tv_key) as TextView
        val option: ImageView = ViewUtils.`$$`(itemView, R.id.iv_option) as ImageView

        init {
            option.setOnTouchListener(this)
        }

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (mLabelItemTouchHelper != null && event.action == MotionEvent.ACTION_DOWN) {
                mLabelItemTouchHelper!!.startDrag(this)
            }
            return false
        }
    }

    private inner class DownloadLabelAdapter(private val mInflater: LayoutInflater) : RecyclerView.Adapter<DownloadLabelHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DownloadLabelHolder {
            val holder = DownloadLabelHolder(mInflater.inflate(R.layout.item_drawer_list, parent, false))
            holder.itemView.setOnClickListener {
                val index = holder.bindingAdapterPosition
                if (index !in mLabels.indices || mRecyclerView?.isInCustomChoice == true) return@setOnClickListener
                val label1: String? = if (index == 0) {
                    null
                } else {
                    mLabels[index]
                }
                if (!ObjectUtils.equal(label1, mLabel)) {
                    mLabel = label1
                    updateForLabel()
                    updateView()
                    closeDrawer(GravityCompat.END)
                }
            }
            holder.itemView.setOnLongClickListener {
                val index = holder.bindingAdapterPosition
                if (index in LABEL_OFFSET until mLabels.size) {
                    val label = mLabels[index]
                    val original = DownloadManager.labelList.getOrNull(index - LABEL_OFFSET) ?: return@setOnLongClickListener false
                    val popupMenu = PopupMenu(requireContext(), holder.option)
                    popupMenu.inflate(R.menu.download_label_option)
                    popupMenu.show()
                    popupMenu.setOnMenuItemClickListener(
                        object : PopupMenu.OnMenuItemClickListener {
                            override fun onMenuItemClick(item: MenuItem): Boolean {
                                if (original.label != label || DownloadManager.labelList.none { it === original }) return false
                                when (item.itemId) {
                                    R.id.menu_label_rename -> {
                                        val builder = EditTextDialogBuilder(
                                            requireContext(),
                                            label,
                                            getString(R.string.download_labels),
                                        )
                                        builder.setTitle(R.string.rename_label_title)
                                        builder.setPositiveButton(android.R.string.ok, null)
                                        val dialog = builder.show()
                                        RenameLabelDialogHelper(builder, dialog, label)
                                        return true
                                    }
                                    R.id.menu_label_remove -> {
                                        MaterialAlertDialogBuilder(requireContext())
                                            .setTitle(R.string.delete_label_title)
                                            .setMessage(getString(R.string.delete_label_message, label))
                                            .setPositiveButton(R.string.delete) { _: DialogInterface?, _: Int ->
                                                // DownloadManager Actions
                                                if (original.label == label && DownloadManager.labelList.any { it === original }) {
                                                    DownloadManager.deleteLabel(label)
                                                }
                                            }
                                            .setNegativeButton(android.R.string.cancel, null)
                                            .show()
                                        return true
                                    }
                                }
                                return false
                            }
                        },
                    )
                }
                return@setOnLongClickListener true
            }
            return holder
        }

        @SuppressLint("SetTextI18n")
        override fun onBindViewHolder(holder: DownloadLabelHolder, position: Int) {
            holder.label.text = "${mLabels[position]} [${labelCounts[position]}]"
            if (position < LABEL_OFFSET) {
                holder.option.visibility = View.GONE
            } else {
                holder.option.visibility = View.VISIBLE
            }
        }

        override fun getItemCount(): Int = mLabels.size
    }

    // A state change can remove a checked row while a confirmation dialog is open.
    private fun confirmSelection(expected: List<DownloadInfo>): Boolean {
        val recycler = mRecyclerView ?: return false
        val checked = recycler.checkedItemPositions ?: return false
        val current = mList ?: return false
        val selected = buildSet {
            for (i in 0 until checked.size) {
                if (checked.valueAt(i)) current.getOrNull(checked.keyAt(i))?.let { add(it) }
            }
        }
        if (recycler.isInCustomChoice && selected.size == expected.size && selected.containsAll(expected) &&
            expected.all { DownloadManager.getDownloadInfo(it.gid) === it && matches(it) }) return true
        showTip(R.string.download_selection_changed, LENGTH_SHORT)
        return false
    }

    private inner class DeleteRangeDialogHelper(
        private val mDownloadInfoList: List<DownloadInfo>,
        private val mGidList: LongList,
        private val mBuilder: CheckBoxDialogBuilder,
    ) : DialogInterface.OnClickListener {
        override fun onClick(dialog: DialogInterface, which: Int) {
            if (which != DialogInterface.BUTTON_POSITIVE || !confirmSelection(mDownloadInfoList)) {
                return
            }

            // Cancel check mode
            if (mRecyclerView != null) {
                mRecyclerView!!.outOfCustomChoiceMode()
            }

            // Delete
            // DownloadManager Actions
            DownloadManager.deleteRangeDownload(mGidList)

            // Delete image files
            val checked = mBuilder.isChecked
            Settings.putRemoveImageFiles(checked)
            if (checked) {
                val files = arrayOfNulls<UniFile>(mDownloadInfoList.size)
                for ((i, info) in mDownloadInfoList.withIndex()) {
                    // Put file
                    files[i] = SpiderDen.getGalleryDownloadDir(info.gid)
                    // DB Actions
                    DownloadManager.removeDownloadDirname(info.gid)
                }
                // Other Actions
                lifecycleScope.launchIO {
                    runCatching {
                        files.forEach { it?.delete() }
                    }
                }
            }
        }
    }

    private inner class MoveDialogHelper(
        private val mLabels: Array<String>,
        private val mDownloadInfoList: List<DownloadInfo>,
    ) : DialogInterface.OnClickListener {
        override fun onClick(dialog: DialogInterface, which: Int) {
            // Cancel check mode
            if (!confirmSelection(mDownloadInfoList)) return
            if (which !in mLabels.indices || mLabels.drop(1) != DownloadManager.labelList.map { it.label }) {
                showTip(R.string.download_selection_changed, LENGTH_SHORT)
                return
            }
            if (null != mRecyclerView) {
                mRecyclerView!!.outOfCustomChoiceMode()
            }
            val label: String? = if (which == 0) {
                null
            } else {
                mLabels[which]
            }
            // DownloadManager Actions
            DownloadManager.changeLabel(mDownloadInfoList, label)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private inner class DownloadHolder(itemView: View) :
        RecyclerView.ViewHolder(itemView),
        View.OnClickListener,
        View.OnTouchListener {
        val thumb: LoadImageView = itemView.findViewById(R.id.thumb)
        val title: TextView = itemView.findViewById(R.id.title)
        val uploader: TextView = itemView.findViewById(R.id.uploader)
        val rating: SimpleRatingView = itemView.findViewById(R.id.rating)
        val category: TextView = itemView.findViewById(R.id.category)
        val start: View = itemView.findViewById(R.id.start)
        val stop: View = itemView.findViewById(R.id.stop)
        val move: View = itemView.findViewById(R.id.move)
        val state: TextView = itemView.findViewById(R.id.state)
        val progressBar: ProgressBar = itemView.findViewById(R.id.progress_bar)
        val percent: TextView = itemView.findViewById(R.id.percent)
        val speed: TextView = itemView.findViewById(R.id.speed)

        init {
            thumb.setOnClickListener(this)
            start.setOnClickListener(this)
            stop.setOnClickListener(this)
            move.setOnTouchListener(this)
            fun reorder(label: Int, delta: Int) {
                ViewCompat.addAccessibilityAction(move, getString(label)) { _, _ ->
                    val index = bindingAdapterPosition
                    if (index < 0 || mList?.getOrNull(index)?.gid != itemId) false
                    else DownloadItemTouchHelperCallback().moveItem(index, index + delta)
                }
            }
            reorder(R.string.download_move_up, -1)
            reorder(R.string.download_move_down, 1)
        }

        fun updateActions(choosing: Boolean) {
            move.visibility = if (!choosing && mSort == 0 && !filtered) View.VISIBLE else View.GONE
            // During selection the row and all of its children toggle the same item.
            val importance = if (choosing) View.IMPORTANT_FOR_ACCESSIBILITY_NO else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            thumb.importantForAccessibility = importance
            start.importantForAccessibility = importance
            stop.importantForAccessibility = importance
        }

        override fun onClick(v: View) {
            val context = context
            val activity: Activity? = mainActivity
            val recyclerView = mRecyclerView
            if (null == context || null == activity || null == recyclerView) {
                return
            }
            val list = mList ?: return
            val size = list.size
            val index = recyclerView.getChildAdapterPosition(itemView)
            if (index < 0 || index >= size) {
                return
            }
            if (list[index].gid != itemId) return
            if (recyclerView.isInCustomChoice) {
                recyclerView.toggleItemChecked(index)
                return
            }
            if (thumb === v) {
                val args = Bundle()
                args.putString(
                    GalleryDetailScene.KEY_ACTION,
                    GalleryDetailScene.ACTION_GALLERY_INFO,
                )
                args.putParcelable(GalleryDetailScene.KEY_GALLERY_INFO, list[index])
                val announcer = Announcer(GalleryDetailScene::class.java).setArgs(args)
                announcer.setTranHelper(EnterGalleryDetailTransaction(thumb))
                startScene(announcer)
            } else if (start === v) {
                val intent = Intent(activity, DownloadService::class.java)
                intent.action = DownloadService.ACTION_START
                intent.putExtra(DownloadService.KEY_GALLERY_INFO, list[index])
                ContextCompat.startForegroundService(activity, intent)
            } else if (stop === v) {
                // DownloadManager Actions
                DownloadManager.stopDownload(list[index].gid)
            }
        }

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (filtered || mSort != 0 || mRecyclerView?.isInCustomChoice != false) return false
            if (mItemTouchHelper != null && event.action == MotionEvent.ACTION_DOWN) {
                mItemTouchHelper!!.startDrag(this)
                return true
            }
            return false
        }
    }

    private inner class DownloadAdapter : RecyclerView.Adapter<DownloadHolder>() {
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

        override fun getItemId(position: Int): Long = if (mList == null || position < 0 || position >= mList!!.size) {
            0
        } else {
            mList!![position].gid
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DownloadHolder {
            val holder = DownloadHolder(mInflater.inflate(R.layout.item_download, parent, false))
            val lp = holder.thumb.layoutParams
            lp.width = mListThumbWidth
            lp.height = mListThumbHeight
            holder.thumb.layoutParams = lp
            return holder
        }

        override fun onViewAttachedToWindow(holder: DownloadHolder) {
            holder.thumb.startCover((mRecyclerView?.scrollState ?: RecyclerView.SCROLL_STATE_IDLE) != RecyclerView.SCROLL_STATE_IDLE)
        }

        override fun onViewDetachedFromWindow(holder: DownloadHolder) {
            holder.thumb.stopCover()
        }

        override fun onViewRecycled(holder: DownloadHolder) {
            holder.thumb.clearImage()
        }

        override fun onBindViewHolder(holder: DownloadHolder, position: Int) {
            val info = mList?.get(position) ?: return holder.thumb.clearImage()
            val flinging = (mRecyclerView?.scrollState ?: RecyclerView.SCROLL_STATE_IDLE) != RecyclerView.SCROLL_STATE_IDLE
            // Preserve the local .thumb lookup and manual long-press retry policy.
            val url = info.thumbUrl
            holder.thumb.bindCover(getThumbKey(info.gid, url), url?.let { encodeMagicRequest(info) }, flinging, autoRetry = false)
            holder.title.text = EhUtils.getSuitableTitle(info)
            holder.uploader.text = info.uploader
            holder.rating.rating = info.rating
            holder.category.bindCategoryBadge(info.category)
            bindForState(holder, info)

            // Update transition name
            ViewCompat.setTransitionName(
                holder.thumb,
                TransitionNameFactory.getThumbTransitionName(info.gid),
            )
            holder.itemView.setOnClickListener {
                if (mainActivity != null && mRecyclerView != null && mList != null) {
                    val index = holder.bindingAdapterPosition
                    if (index !in mList!!.indices) return@setOnClickListener
                    if (mRecyclerView!!.isInCustomChoice) {
                        mRecyclerView!!.toggleItemChecked(index)
                    } else {
                        if (index in 0 until mList!!.size) {
                            val intent = Intent(mainActivity!!, GalleryActivity::class.java)
                            intent.action = GalleryActivity.ACTION_EH
                            intent.putExtra(GalleryActivity.KEY_GALLERY_INFO, mList!![index])
                            startActivity(intent)
                        }
                    }
                }
            }
            holder.itemView.setOnLongClickListener {
                if (mRecyclerView != null && holder.bindingAdapterPosition != RecyclerView.NO_POSITION) {
                    if (!mRecyclerView!!.isInCustomChoice) {
                        mRecyclerView!!.intoCustomChoiceMode()
                    }
                    mRecyclerView!!.toggleItemChecked(holder.bindingAdapterPosition)
                    return@setOnLongClickListener true
                }
                return@setOnLongClickListener false
            }
        }

        override fun onBindViewHolder(
            holder: DownloadHolder,
            position: Int,
            payloads: MutableList<Any>,
        ) {
            if (payloads.any { it == PAYLOAD_STATE }) {
                mList?.let { bindForState(holder, it[position]) }
            } else {
                super.onBindViewHolder(holder, position, payloads)
            }
        }

        override fun getItemCount(): Int = if (mList == null) 0 else mList!!.size
    }

    private inner class DownloadChoiceListener : CustomChoiceListener {
        override fun onIntoCustomChoice(view: EasyRecyclerView) {
            updateActions(view, true)
            this@DownloadsScene.view?.findViewById<View>(R.id.clear_filters)?.isEnabled = false
            this@DownloadsScene.view?.findViewById<View>(R.id.filter_summary)?.isEnabled = false
            bulkBar?.show(view.checkedItemCount)
            // Lock drawer
            setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START)
            setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.END)
        }

        override fun onOutOfCustomChoice(view: EasyRecyclerView) {
            updateActions(view, false)
            this@DownloadsScene.view?.findViewById<View>(R.id.clear_filters)?.isEnabled = true
            this@DownloadsScene.view?.findViewById<View>(R.id.filter_summary)?.isEnabled = true
            bulkBar?.hide()
            // Unlock drawer
            setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.START)
            setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.END)
        }

        private fun updateActions(view: EasyRecyclerView, choosing: Boolean) {
            for (i in 0 until view.childCount) {
                (view.getChildViewHolder(view.getChildAt(i)) as? DownloadHolder)?.updateActions(choosing)
            }
        }

        override fun onItemCheckedStateChanged(
            view: EasyRecyclerView,
            position: Int,
            id: Long,
            checked: Boolean,
        ) {
            if (view.checkedItemCount == 0) {
                view.outOfCustomChoiceMode()
            } else {
                bulkBar?.update(view.checkedItemCount)
            }
        }
    }

    private inner class RenameLabelDialogHelper(
        private val mBuilder: EditTextDialogBuilder,
        private val mDialog: AlertDialog,
        private val mOriginalLabel: String?,
    ) : View.OnClickListener {
        init {
            val button: Button = mDialog.getButton(DialogInterface.BUTTON_POSITIVE)
            button.setOnClickListener(this)
        }

        override fun onClick(v: View) {
            context ?: return
            val text = mBuilder.text
            if (TextUtils.isEmpty(text)) {
                mBuilder.setError(getString(R.string.label_text_is_empty))
            } else if (getString(R.string.download_all) == text || getString(R.string.default_download_label_name) == text) {
                mBuilder.setError(getString(R.string.label_text_is_invalid))
            } else if (DownloadManager.containLabel(text)) {
                mBuilder.setError(getString(R.string.label_text_exist))
            } else {
                mBuilder.setError(null)
                mDialog.dismiss()
                // DownloadManager Actions
                DownloadManager.renameLabel(mOriginalLabel!!, text)
            }
        }
    }

    private inner class NewLabelDialogHelper(
        private val mBuilder: EditTextDialogBuilder,
        private val mDialog: AlertDialog,
    ) : View.OnClickListener {
        init {
            val button: Button = mDialog.getButton(DialogInterface.BUTTON_POSITIVE)
            button.setOnClickListener(this)
        }

        override fun onClick(v: View) {
            context ?: return
            val text = mBuilder.text
            if (TextUtils.isEmpty(text)) {
                mBuilder.setError(getString(R.string.label_text_is_empty))
            } else if (getString(R.string.download_all) == text || getString(R.string.default_download_label_name) == text) {
                mBuilder.setError(getString(R.string.label_text_is_invalid))
            } else if (DownloadManager.containLabel(text)) {
                mBuilder.setError(getString(R.string.label_text_exist))
            } else {
                mBuilder.setError(null)
                mDialog.dismiss()
                // DownloadManager Actions
                DownloadManager.addLabel(text)
            }
        }
    }

    private inner class DownloadLabelItemTouchHelperCallback : ItemTouchHelper.Callback() {
        override fun getMovementFlags(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
        ): Int {
            val position = viewHolder.bindingAdapterPosition
            return if (position < LABEL_OFFSET) {
                makeMovementFlags(0, 0)
            } else {
                makeMovementFlags(
                    ItemTouchHelper.UP or ItemTouchHelper.DOWN,
                    0,
                )
            }
        }

        override fun isLongPressDragEnabled(): Boolean = false

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            val fromPosition = viewHolder.bindingAdapterPosition
            val toPosition = target.bindingAdapterPosition
            if (fromPosition == toPosition || fromPosition !in LABEL_OFFSET until mLabels.size || toPosition !in LABEL_OFFSET until mLabels.size) {
                return false
            }
            // DownloadManager Actions
            movingLabel = true
            try {
                DownloadManager.moveLabel(fromPosition - LABEL_OFFSET, toPosition - LABEL_OFFSET)
                initLabels()
                mLabelAdapter?.notifyItemMoved(fromPosition, toPosition)
            } finally {
                movingLabel = false
            }
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}
    }

    private inner class DownloadItemTouchHelperCallback : ItemTouchHelper.Callback() {
        override fun getMovementFlags(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
        ): Int = makeMovementFlags(
            if (filtered || mSort != 0 || mRecyclerView?.isInCustomChoice == true) 0 else ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        )

        override fun isLongPressDragEnabled(): Boolean = false

        // Adapted from EhViewer-NekoInverter/EhViewer 15869b96 (小白-白) for zhviewer's dp2pix.
        override fun canDropOver(
            recyclerView: RecyclerView,
            current: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            // Keep the first attached child as the grid anchor until we reach the top.
            return target.itemView !== recyclerView.layoutManager?.getChildAt(0) || !recyclerView.canScrollVertically(-1)
        }

        override fun interpolateOutOfBoundsScroll(
            recyclerView: RecyclerView,
            viewSize: Int,
            viewSizeOutOfBounds: Int,
            totalSize: Int,
            msSinceStartScroll: Long,
        ): Int {
            if (viewSizeOutOfBounds == 0 || viewSize == 0) return 0
            val direction = if (viewSizeOutOfBounds > 0) 1 else -1
            val outOfBoundsRatio = (abs(viewSizeOutOfBounds.toFloat()) / viewSize).coerceAtMost(1f)
            val edgeFactor = outOfBoundsRatio * (2f - outOfBoundsRatio)
            val timeFactor = (msSinceStartScroll / 2000f).coerceIn(0.25f, 1f)
            val baseSpeed = if (direction < 0) 2f * (edgeFactor * 4f).coerceAtMost(1f) else 2f
            val speed = baseSpeed + 7f * edgeFactor * timeFactor
            return direction * LayoutUtils.dp2pix(recyclerView.context, speed).coerceAtLeast(1)
        }

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            return moveItem(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
        }

        fun moveItem(fromPosition: Int, toPosition: Int): Boolean {
            val list = mList ?: return false
            if (fromPosition !in list.indices || toPosition !in list.indices) return false
            if (filtered || mSort != 0 || mRecyclerView?.isInCustomChoice == true ||
                fromPosition < 0 || toPosition < 0 || fromPosition == toPosition) {
                return false
            }
            // DownloadManager Actions
            when (mLabel) {
                null -> {
                    DownloadManager.moveDownload(fromPosition, toPosition)
                }
                getString(R.string.default_download_label_name) -> {
                    DownloadManager.moveDownload(null, fromPosition, toPosition)
                }
                else -> {
                    DownloadManager.moveDownload(mLabel, fromPosition, toPosition)
                }
            }
            list.add(toPosition, list.removeAt(fromPosition))
            rowStates.add(toPosition, rowStates.removeAt(fromPosition))
            for (i in minOf(fromPosition, toPosition)..maxOf(fromPosition, toPosition)) rowByGid[list[i].gid] = i
            mAdapter?.notifyItemMoved(fromPosition, toPosition)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}
    }

    companion object {
        const val KEY_GID = "gid"
        const val KEY_ACTION = "action"
        const val ACTION_CLEAR_DOWNLOAD_SERVICE = "clear_download_service"
        private val PATTERN_AUTHOR = Regex("^(?:\\([^\\[\\]()]+\\))?\\s*\\[([^\\[\\]]+)]")
        private val PATTERN_NAME = Regex("^(?:\\([^\\[\\]()]+\\))?\\s*(?:\\[[^\\[\\]]+])?\\s*(.+)")
        private const val KEY_LABEL = "label"
        private const val KEY_QUERY = "download_query"
        private const val KEY_STATE = "download_state"
        private const val LABEL_OFFSET = 2
        private const val PAYLOAD_STATE = 0

        private fun getAuthor(title: String): String {
            val matcher = PATTERN_AUTHOR.find(title) ?: return ""
            return matcher.groupValues[1].trim { it <= ' ' }
        }

        private fun getName(title: String): String {
            val matcher = PATTERN_NAME.find(title) ?: return title
            return matcher.groupValues[1].trim { it <= ' ' }
        }
    }
}

internal fun downloadTargets(action: Int, all: List<DownloadInfo>, visible: List<DownloadInfo>): List<DownloadInfo> {
    val scope = if (action == R.id.action_start_all_reversed) visible.asReversed() else all
    return scope.filter {
        when (action) {
            R.id.action_reset_reading_progress -> true
            R.id.action_stop_all -> it.state == DownloadInfo.STATE_WAIT || it.state == DownloadInfo.STATE_DOWNLOAD
            R.id.action_start_all, R.id.action_start_all_reversed -> it.state == DownloadInfo.STATE_NONE || it.state == DownloadInfo.STATE_FAILED
            else -> false
        }
    }
}
