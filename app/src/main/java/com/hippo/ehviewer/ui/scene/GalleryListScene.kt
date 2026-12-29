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

import android.animation.Animator
import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.text.InputType
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewPropertyAnimator
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
import androidx.annotation.IntDef
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.doOnPreDraw
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.CalendarConstraints.DateValidator
import com.google.android.material.datepicker.CompositeDateValidator
import com.google.android.material.datepicker.DateValidatorPointBackward
import com.google.android.material.datepicker.DateValidatorPointForward
import com.google.android.material.datepicker.MaterialDatePicker
import com.hippo.app.EditTextCheckBoxDialogBuilder
import com.hippo.app.EditTextDialogBuilder
import com.hippo.drawable.DrawerArrowDrawable
import com.hippo.easyrecyclerview.EasyRecyclerView
import com.hippo.easyrecyclerview.FastScroller.OnDragHandlerListener
import com.hippo.easyrecyclerview.LayoutManagerUtils
import com.hippo.easyrecyclerview.LinearDividerItemDecoration
import com.hippo.ehviewer.EhApplication.Companion.ehDatabase
import com.hippo.ehviewer.dao.SavedSearches
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.WindowInsetsAnimationHelper
import com.hippo.ehviewer.client.EhClient
import com.hippo.ehviewer.client.EhRequest
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_SUBSCRIPTION
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_TOPLIST
import com.hippo.ehviewer.client.data.ListUrlBuilder.Companion.MODE_WHATS_HOT
import com.hippo.ehviewer.client.exception.EhException
import com.hippo.ehviewer.client.parser.GalleryDetailUrlParser
import com.hippo.ehviewer.client.parser.GalleryListParser
import com.hippo.ehviewer.client.parser.GalleryPageUrlParser
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.dao.QuickSearch
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.ui.CommonOperations
import com.hippo.ehviewer.ui.GalleryActivity
import com.hippo.ehviewer.ui.dialog.SelectItemWithIconAdapter
import com.hippo.ehviewer.widget.GalleryInfoContentHelper
import com.hippo.ehviewer.widget.SearchBar
import com.hippo.ehviewer.widget.SearchBar.OnStateChangeListener
import com.hippo.ehviewer.widget.SearchBar.Suggestion
import com.hippo.ehviewer.widget.SearchBar.SuggestionProvider
import com.hippo.ehviewer.widget.filterSummary
import com.hippo.ehviewer.widget.QuickFilters
import com.hippo.ehviewer.widget.SearchLayout
import com.hippo.scene.Announcer
import com.hippo.scene.SceneFragment
import com.hippo.util.getParcelableCompat
import com.hippo.util.toEpochMillis
import com.hippo.view.BringOutTransition
import com.hippo.view.ViewTransition
import com.hippo.widget.ContentLayout
import com.hippo.ehviewer.widget.PageTools
import com.hippo.widget.SearchBarMover
import com.hippo.yorozuya.AnimationUtils
import com.hippo.yorozuya.LayoutUtils
import com.hippo.yorozuya.MathUtils
import com.hippo.yorozuya.SimpleAnimatorListener
import com.hippo.yorozuya.ViewUtils
import kotlin.time.Clock
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.todayIn
import kotlinx.parcelize.Parcelize
import rikka.core.res.resolveColor

class GalleryListScene :
    BaseScene(),
    OnDragHandlerListener,
    OnStateChangeListener,
    SearchLayout.Helper,
    SearchBarMover.Helper,
    SearchBar.Helper,
    View.OnClickListener {
    private val mDownloadManager = DownloadManager

    private val mOnScrollListener: RecyclerView.OnScrollListener =
        object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {}
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                mHelper?.updatePaging()
                if (dy >= mHideActionFabSlop) {
                    hideActionFab()
                } else if (dy <= -mHideActionFabSlop / 2) {
                    showActionFab()
                }
            }
        }

    private val mActionFabAnimatorListener: Animator.AnimatorListener =
        object : SimpleAnimatorListener() {
            override fun onAnimationEnd(animation: Animator) {
                if (null != mFabLayout) {
                    (mFabLayout!!.primaryFab as View?)!!.visibility = View.INVISIBLE
                }
            }
        }

    private val mSearchFabAnimatorListener: Animator.AnimatorListener =
        object : SimpleAnimatorListener() {
            override fun onAnimationEnd(animation: Animator) {
                if (null != mSearchFab) {
                    mSearchFab!!.visibility = View.INVISIBLE
                }
            }
        }

    private val selectImageLauncher =
        registerForActivityResult<PickVisualMediaRequest, Uri>(
            ActivityResultContracts.PickVisualMedia(),
        ) { result: Uri? -> mSearchLayout?.setImageUri(result) }

    private lateinit var mUrlBuilder: ListUrlBuilder
    private var mQuickSearchList = mutableListOf<QuickSearch>()
    private var savedAdapter: QsDrawerAdapter? = null
    private var orderChanged = false
    private var mRecyclerView: EasyRecyclerView? = null
    private var mAdapter: GalleryListAdapter? = null
    private var mHelper: GalleryListHelper? = null
    private var mViewTransition: ViewTransition? = null
    private var mSearchBar: SearchBar? = null
    private var mSearchBarMover: SearchBarMover? = null
    private var mSearchFab: View? = null
    private var mSearchLayout: SearchLayout? = null
    private var mLeftDrawable: DrawerArrowDrawable? = null
    private var filters: QuickFilters? = null
    private var fabAnimator: ViewPropertyAnimator? = null
    private var sources: BrowseSources? = null
    private var mFabLayout: PageTools? = null
    private var mHideActionFabSlop = 0
    private var mShowActionFab = true
    private var mDrawerViewTransition: ViewTransition? = null
    private var mItemTouchHelper: ItemTouchHelper? = null

    @State
    private var mState = STATE_NORMAL

    // Double click to exit
    private var mPressBackTime: Long = 0
    private var mNavCheckedId = 0
    private var mHasFirstRefresh = false
    private var mIsTopList = false

    override fun getNavCheckedItem(): Int = mNavCheckedId

    private fun handleArgs(args: Bundle?) {
        args ?: return
        mUrlBuilder = when (args.getString(KEY_ACTION)) {
            ACTION_HOMEPAGE -> ListUrlBuilder()
            ACTION_SUBSCRIPTION -> ListUrlBuilder(MODE_SUBSCRIPTION)
            ACTION_WHATS_HOT -> ListUrlBuilder(MODE_WHATS_HOT)
            ACTION_TOP_LIST -> ListUrlBuilder(MODE_TOPLIST, mKeyword = Settings.defaultTopList)
            ACTION_LIST_URL_BUILDER -> args.getParcelableCompat<ListUrlBuilder>(KEY_LIST_URL_BUILDER)
                ?.copy() ?: ListUrlBuilder()
            else -> throw IllegalStateException("Wrong KEY_ACTION:${args.getString(KEY_ACTION)} when handle args!")
        }
    }

    override fun onNewArguments(args: Bundle) {
        handleArgs(args)
        onUpdateUrlBuilder()
        mHelper?.openEntry()
        setState(STATE_NORMAL)
        mSearchBarMover?.showSearchBar()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            onInit()
        } else {
            onRestore(savedInstanceState)
        }
    }

    @Parcelize
    private data class Anchor(val position: Int, val gid: Long, val top: Int, val mode: Int) : Parcelable

    @Parcelize
    private data class Page(val number: Int, val index: String?, val next: Boolean, val seek: String?) : Parcelable

    @Parcelize
    private data class Recovery(val page: Page, val anchor: Anchor?, val lastAttempt: Boolean = false) : Parcelable

    private var returnAnchor: Anchor? = null

    private fun visibleAnchor(): Anchor? {
        val list = mRecyclerView
        return if (list != null && mState == STATE_NORMAL && mHelper?.shownViewIndex == 0) {
            val manager = list.layoutManager ?: return null
            val first = (0 until manager.childCount).asSequence().mapNotNull { manager.getChildAt(it) }.firstOrNull {
                it.bottom > 0 && it.top < list.height && list.getChildAdapterPosition(it) != RecyclerView.NO_POSITION
            }
            first?.let { child ->
                val position = list.getChildAdapterPosition(child)
                mHelper?.visibleAt(position)?.let { Anchor(position, it.gid, child.top, Settings.listMode) }
            }
        } else null
    }

    override fun onPause() {
        mFabLayout?.close()
        mRecyclerView?.stopScroll()
        returnAnchor = visibleAnchor() ?: returnAnchor
        super.onPause()
    }

    private fun restoreAnchor() {
        val anchor = returnAnchor ?: return
        returnAnchor = null
        val list = mRecyclerView ?: return
        list.doOnPreDraw {
            if (mRecyclerView !== list || anchor.mode != Settings.listMode ||
                mHelper?.visibleAt(anchor.position)?.gid != anchor.gid
            ) return@doOnPreDraw
            val child = list.layoutManager?.findViewByPosition(anchor.position) ?: return@doOnPreDraw
            if (child.top != anchor.top) list.scrollBy(0, child.top - anchor.top)
        }
    }

    override fun onResume() {
        super.onResume()
        mAdapter?.type = Settings.listMode
        mHelper?.updateProjection()
        if (mHelper?.waitingForMarks != true) restoreAnchor()
        mAdapter?.refreshMarks()
        mSearchBar?.let { updateLayoutButton(it, it.getState()) }
    }

    private fun updateLayoutButton(bar: SearchBar, state: Int) {
        val normal = state == SearchBar.STATE_NORMAL
        val active = normal && (mUrlBuilder.hasFilters || hiding)
        sources?.bind(mUrlBuilder.sourceDestination, normal && !active)
        bar.findViewById<View>(R.id.search_menu).contentDescription = getString(if (normal) R.string.open_navigation else R.string.nav_back)
        bar.findViewById<View>(R.id.active_filters).visibility = if (active) View.VISIBLE else View.GONE
        if (active) bar.findViewById<TextView>(R.id.filter_summary).apply {
            text = listOfNotNull(
                if (hiding) getString(R.string.hide_finished) else null,
                mUrlBuilder.filterSummary(context).ifBlank { null },
            ).joinToString(" · ")
            contentDescription = getString(R.string.edit_filters, text)
            androidx.appcompat.widget.TooltipCompat.setTooltipText(this, contentDescription)
        }
        bar.findViewById<ImageView>(R.id.search_action).apply {
            setImageResource(when {
                !normal -> R.drawable.v_close_dark_x24
                active -> R.drawable.baseline_filter_active_24
                else -> R.drawable.v_filter_dark_x24
            })
            contentDescription = getString(when {
                !normal -> R.string.clear_all
                active -> R.string.quick_filtered
                !mUrlBuilder.supportsFilters -> R.string.search_advance
                else -> R.string.download_filter
            })
            androidx.appcompat.widget.TooltipCompat.setTooltipText(this, contentDescription)
        }
        val toggle = bar.findViewById<ImageView>(R.id.toggle_layout)
        toggle.visibility = if (state == SearchBar.STATE_NORMAL) View.VISIBLE else View.GONE
        val grid = Settings.listMode == GalleryAdapter.TYPE_GRID
        toggle.setImageResource(if (grid) R.drawable.baseline_view_list_24 else R.drawable.baseline_view_module_24)
        toggle.contentDescription = getString(if (grid) R.string.settings_eh_list_mode_detail else R.string.settings_eh_list_mode_thumb)
        androidx.appcompat.widget.TooltipCompat.setTooltipText(toggle, toggle.contentDescription)
    }

    private fun toggleGalleryLayout() {
        val adapter = mAdapter ?: return
        val list = mRecyclerView ?: return
        list.stopScroll()
        val first = list.getChildAt(0)?.let { list.getChildAdapterPosition(it) } ?: 0
        Settings.listMode = if (adapter.type == GalleryAdapter.TYPE_GRID) GalleryAdapter.TYPE_LIST else GalleryAdapter.TYPE_GRID
        adapter.type = Settings.listMode
        mHelper?.updateProjection()
        if (first in 0 until adapter.itemCount) list.scrollToPosition(first)
        mSearchBar?.let { updateLayoutButton(it, it.getState()) }
    }

    private fun onInit() {
        handleArgs(arguments)
    }

    private fun onRestore(savedInstanceState: Bundle) {
        mHasFirstRefresh = savedInstanceState.getBoolean(KEY_HAS_FIRST_REFRESH)
        mUrlBuilder = savedInstanceState.getParcelableCompat(KEY_LIST_URL_BUILDER)!!
        mState = savedInstanceState.getInt(KEY_STATE)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val hasFirstRefresh: Boolean = if (mHelper != null && 1 == mHelper!!.shownViewIndex) {
            false
        } else {
            mHasFirstRefresh
        }
        outState.putBoolean(KEY_HAS_FIRST_REFRESH, hasFirstRefresh)
        outState.putParcelable(KEY_LIST_URL_BUILDER, mUrlBuilder)
        outState.putInt(KEY_STATE, mState)
    }

    private fun setSearchBarHint(searchBar: SearchBar) {
        searchBar.setEditTextHint(getString(if (EhUtils.isExHentai) R.string.gallery_list_search_bar_hint_exhentai else R.string.gallery_list_search_bar_hint_e_hentai))
    }

    private fun setSearchBarSuggestionProvider(searchBar: SearchBar) {
        searchBar.setSuggestionProvider(object : SuggestionProvider {
            override fun providerSuggestions(text: String): List<Suggestion>? {
                val result1 = GalleryDetailUrlParser.parse(text, false)
                if (result1 != null) {
                    return listOf<Suggestion>(
                        GalleryDetailUrlSuggestion(
                            result1.gid,
                            result1.token,
                        ),
                    )
                }
                val result2 = GalleryPageUrlParser.parse(text, false)
                if (result2 != null) {
                    return listOf<Suggestion>(
                        GalleryPageUrlSuggestion(
                            result2.gid,
                            result2.pToken,
                            result2.page,
                        ),
                    )
                }
                return null
            }
        })
    }

    private fun wrapTagKeyword(keyword: String): String = if (keyword.endsWith(':')) {
        keyword
    } else if (keyword.contains(" ")) {
        val tag = keyword.substringAfter(':')
        val prefix = keyword.dropLast(tag.length)
        "$prefix\"$tag$\""
    } else {
        "$keyword$"
    }

    // Update search bar title, drawer checked item
    private fun onUpdateUrlBuilder() {
        val resources = resourcesOrNull
        if (resources == null || mSearchLayout == null || mFabLayout == null) {
            return
        }
        var keyword = mUrlBuilder.keyword
        val category = mUrlBuilder.category
        val mode = mUrlBuilder.mode
        val isPopular = mode == MODE_WHATS_HOT
        val isTopList = mode == MODE_TOPLIST

        if (isTopList != mIsTopList) {
            mIsTopList = isTopList
            recreateDrawerView()
        }
        mFabLayout!!.gallery(isTopList, isPopular)

        // Update normal search mode
        mSearchLayout!!.setNormalSearchMode(if (mode == MODE_SUBSCRIPTION) R.id.search_subscription_search else R.id.search_normal_search)

        // Update search edit text
        if (!TextUtils.isEmpty(keyword) && null != mSearchBar && !mIsTopList) {
            if (mode == ListUrlBuilder.MODE_TAG) {
                keyword = wrapTagKeyword(keyword!!)
            }
            mSearchBar!!.setText(keyword!!)
            mSearchBar!!.cursorToEnd()
        } else {
            mSearchBar?.setText("")
        }

        // Update title
        val title = getSuitableTitleForUrlBuilder(resources, mUrlBuilder, true) ?: resources.getString(R.string.search)
        mSearchBar?.setTitle(if (mUrlBuilder.sourceDestination == R.id.nav_homepage) getString(R.string.browse_search) else title)
        mSearchBar?.let { updateLayoutButton(it, it.getState()) }
        updateFilterPadding()

        // Update nav checked item
        val checkedItemId: Int = when (mode) {
            ListUrlBuilder.MODE_NORMAL -> if (EhUtils.NONE == category && TextUtils.isEmpty(keyword)) R.id.nav_homepage else 0
            MODE_SUBSCRIPTION -> R.id.nav_subscription
            MODE_WHATS_HOT -> R.id.nav_whats_hot
            MODE_TOPLIST -> R.id.nav_toplist
            ListUrlBuilder.MODE_TAG, ListUrlBuilder.MODE_UPLOADER, ListUrlBuilder.MODE_IMAGE_SEARCH -> 0
            else -> throw IllegalStateException("Unexpected value: $mode")
        }
        setNavCheckedItem(checkedItemId)
        mNavCheckedId = checkedItemId
    }

    private val canHide get() = mUrlBuilder.supportsFilters && Settings.showReadingMarks &&
        (Settings.listMode != GalleryAdapter.TYPE_GRID || Settings.thumbShowTitle)
    private val hiding get() = canHide && Settings.hideFinished

    private fun setHiding(enabled: Boolean) {
        Settings.hideFinished = enabled
        mHelper?.updateProjection()
    }

    private fun updateFilterPadding() {
        mSearchBar?.let { bar ->
            val row = bar.findViewById<View>(R.id.active_filters)
            // The browse shortcuts and the applied filter summary share one slot.
            val hasRow = mUrlBuilder.sourceDestination != 0 || mUrlBuilder.hasFilters || hiding
            val extra = if (hasRow) resources.getDimensionPixelSize(R.dimen.filter_summary_height) else 0
            val delta = extra - (row.tag as? Int ?: 0)
            if (delta != 0) {
                row.tag = extra
                val content = (bar.parent as View).findViewById<ContentLayout>(R.id.content_layout)
                content.setFitPaddingTop(resources.getDimensionPixelOffset(R.dimen.gallery_padding_top_search_bar) + extra)
                for (v in listOf(content.recyclerView, content.fastScroller)) {
                    v.setPadding(v.paddingLeft, v.paddingTop + delta, v.paddingRight, v.paddingBottom)
                }
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val view = inflater.inflate(R.layout.scene_gallery_list, container, false)
        val context = requireContext()
        mHideActionFabSlop = ViewConfiguration.get(context).scaledTouchSlop
        mShowActionFab = true
        val mainLayout = ViewUtils.`$$`(view, R.id.main_layout)
        val mContentLayout = ViewUtils.`$$`(mainLayout, R.id.content_layout) as ContentLayout
        mRecyclerView = mContentLayout.recyclerView
        val fastScroller = mContentLayout.fastScroller
        mSearchLayout = ViewUtils.`$$`(mainLayout, R.id.search_layout) as SearchLayout
        mSearchBar = ViewUtils.`$$`(mainLayout, R.id.search_bar) as SearchBar
        mFabLayout = ViewUtils.`$$`(mainLayout, R.id.fab_layout) as PageTools
        mSearchFab = ViewUtils.`$$`(mainLayout, R.id.search_fab)
        ViewCompat.setWindowInsetsAnimationCallback(
            view,
            WindowInsetsAnimationHelper(
                WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_STOP,
                mFabLayout,
                mSearchFab!!.parent as View,
            ),
        )
        val paddingTopSB = resources.getDimensionPixelOffset(R.dimen.gallery_padding_top_search_bar)
        val paddingBottomFab = resources.getDimensionPixelOffset(R.dimen.gallery_padding_bottom_fab)
        mViewTransition = BringOutTransition(mContentLayout, mSearchLayout)
        view.findViewById<View>(R.id.show_finished_results).setOnClickListener { setHiding(false) }
        view.findViewById<View>(R.id.results_next).setOnClickListener { mHelper?.step(true) }
        view.findViewById<View>(R.id.results_prev).setOnClickListener { mHelper?.step(false) }
        mHelper = GalleryListHelper()
        mContentLayout.setHelper(mHelper!!)
        mContentLayout.fastScroller.setOnDragHandlerListener(this)
        mContentLayout.setFitPaddingTop(paddingTopSB)
        mAdapter = GalleryListAdapter(
            inflater,
            resources,
            mRecyclerView!!,
            Settings.listMode,
        )
        viewLifecycleOwner.lifecycle.addObserver(mHelper!!)
        viewLifecycleOwner.lifecycle.addObserver(mAdapter!!.readingBadges)
        viewLifecycleOwner.lifecycle.addObserver(mAdapter!!.downloadBadges)
        viewLifecycleOwner.lifecycle.addObserver(mAdapter!!.favouriteBadges)
        mRecyclerView!!.clipToPadding = false
        mRecyclerView!!.clipChildren = false
        mRecyclerView!!.addOnScrollListener(mOnScrollListener)
        fastScroller.setPadding(
            fastScroller.paddingLeft,
            fastScroller.paddingTop + paddingTopSB,
            fastScroller.paddingRight,
            fastScroller.paddingBottom,
        )
        mLeftDrawable = DrawerArrowDrawable(context, theme.resolveColor(android.R.attr.colorControlNormal))
        mSearchBar!!.setLeftDrawable(mLeftDrawable!!)
        mSearchBar!!.setHelper(this)
        mSearchBar!!.setOnStateChangeListener(this)
        mSearchBar!!.apply {
            val title = findViewById<View>(R.id.search_title)
            title.setPadding(title.paddingLeft, title.paddingTop, title.paddingLeft * 2, title.paddingBottom)
            findViewById<View>(R.id.toggle_layout).setOnClickListener { toggleGalleryLayout() }
            findViewById<View>(R.id.filter_summary).setOnClickListener { onClickRightIcon() }
            findViewById<View>(R.id.clear_filters).apply {
                androidx.appcompat.widget.TooltipCompat.setTooltipText(this, contentDescription)
                setOnClickListener {
                    if (hiding) setHiding(false)
                    applyFilters(mUrlBuilder.copy(category = EhUtils.NONE, minRating = -1, pageFrom = -1, pageTo = -1, advanceSearch = -1))
                }
            }
        }
        setSearchBarHint(mSearchBar!!)
        setSearchBarSuggestionProvider(mSearchBar!!)
        mSearchLayout!!.setHelper(this)
        mSearchLayout!!.setPadding(
            mSearchLayout!!.paddingLeft,
            mSearchLayout!!.paddingTop + paddingTopSB,
            mSearchLayout!!.paddingRight,
            mSearchLayout!!.paddingBottom + paddingBottomFab,
        )
        mFabLayout!!.bind({ mState == STATE_NORMAL }, ::runPageTool)
        mFabLayout!!.onExpand = ::onExpand
        addAboveSnackView(mFabLayout!!)
        mSearchFab!!.contentDescription = getString(R.string.search)
        sources = BrowseSources(mSearchBar!!, { id ->
            mainActivity?.findViewById<com.google.android.material.navigation.NavigationView>(R.id.nav_view)
                ?.menu?.performIdentifierAction(id, 0)
        }) { openDrawer(GravityCompat.END) }
        mSearchFab!!.setOnClickListener(this)
        mSearchBarMover = SearchBarMover(this, mSearchBar, mRecyclerView, mSearchLayout)

        // Update list url builder
        onUpdateUrlBuilder()

        // Restore state
        val newState = mState
        mState = STATE_NORMAL
        setState(newState, false)

        return view
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        // The content view may already have restored rows or requested its saved cursor.
        val helper = mHelper ?: return
        if (!helper.requested && (!mHasFirstRefresh || helper.shownViewIndex == 1 ||
                helper.shownViewIndex == 0 && helper.size() == 0)) {
            mHasFirstRefresh = true
            helper.openEntry()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        if (null != mSearchBarMover) {
            mSearchBarMover!!.cancelAnimation()
            mSearchBarMover = null
        }
        if (mHelper?.shownViewIndex == 1) mHasFirstRefresh = false
        if (null != mRecyclerView) {
            mRecyclerView!!.stopScroll()
            mRecyclerView = null
        }
        if (null != mFabLayout) {
            removeAboveSnackView(mFabLayout!!)
            mFabLayout = null
        }
        mAdapter = null
        mHelper = null
        mSearchLayout = null
        mSearchBar = null
        mSearchFab = null
        mViewTransition = null
        mLeftDrawable = null
        filters?.dismiss()
        filters = null
        sources = null
    }

    private fun QuickSearch.savedCursor(): String? = name?.substringAfterLast('@', "")
        ?.takeIf { it.toLongOrNull()?.let { gid -> gid > 0 } == true && it.all { digit -> digit in '0'..'9' } }

    private fun QuickSearch.displayName(): String = if (savedCursor() == null) name.orEmpty() else name.orEmpty().substringBeforeLast('@')

    private fun updateDrawerView(animation: Boolean) {
        if (null == mDrawerViewTransition) {
            return
        }
        if (mIsTopList || mQuickSearchList.isNotEmpty()) {
            mDrawerViewTransition!!.showView(0, animation)
        } else {
            mDrawerViewTransition!!.showView(1, animation)
        }
    }

    private fun showQuickSearchTipDialog() {
        val context = context ?: return
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.readme)
            .setMessage(R.string.add_quick_search_tip)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showAddQuickSearchDialog(adapter: QsDrawerAdapter) {
        val context = context
        if (null == context || null == mHelper) {
            return
        }

        // Can't add image search as quick search
        if (ListUrlBuilder.MODE_IMAGE_SEARCH == mUrlBuilder.mode) {
            showTip(R.string.image_search_not_quick_search, LENGTH_LONG)
            return
        }

        // Get next gid
        val gi = mHelper!!.visibleAt(LayoutManagerUtils.getFirstVisibleItemPosition(mRecyclerView!!.layoutManager!!))
        val next = if (gi != null) "@" + (gi.gid + 1) else null

        // Check duplicate
        for (q in mQuickSearchList) {
            if (mUrlBuilder.equalsQuickSearch(q)) {
                if (next != null && q.savedCursor() == next.drop(1)) {
                    showTip(getString(R.string.duplicate_quick_search, q.displayName()), LENGTH_LONG)
                    return
                }
            }
        }

        val builder = EditTextCheckBoxDialogBuilder(
            context,
            getSuitableTitleForUrlBuilder(context.resources, mUrlBuilder, false),
            getString(R.string.quick_search),
            getString(R.string.save_progress),
            Settings.qSSaveProgress,
        )
        builder.setTitle(R.string.add_quick_search_dialog_title)
        builder.setPositiveButton(android.R.string.ok, null)
        val dialog = builder.show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            if (adapter !== savedAdapter || adapter.busy) return@setOnClickListener
            val name = builder.text.trim()
            val checked = builder.isChecked
            val stored = if (checked && next != null) name + next else name
            if (name.isEmpty()) {
                builder.setError(getString(R.string.name_is_empty))
                return@setOnClickListener
            }
            if (mQuickSearchList.any { it.name == stored }) {
                builder.setError(getString(R.string.duplicate_name))
                return@setOnClickListener
            }
            val row = mUrlBuilder.toQuickSearch().copy(name = stored)
            Settings.putQSSaveProgress(checked)
            adapter.submit(SavedSearches.shared.add(row))
            dialog.dismiss()
        }
    }

    override fun onDestroyDrawerView() {
        savedAdapter?.persistOrder()
        savedAdapter = null
        mItemTouchHelper?.attachToRecyclerView(null)
        mItemTouchHelper = null
        mDrawerViewTransition = null
        super.onDestroyDrawerView()
    }

    override fun onCreateDrawerView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val view = inflater.inflate(R.layout.drawer_list_rv, container, false)
        val toolbar = ViewUtils.`$$`(view, R.id.toolbar) as Toolbar
        val tip = ViewUtils.`$$`(view, R.id.tip) as TextView
        val recyclerView = view.findViewById<EasyRecyclerView>(R.id.recycler_view_drawer)
        mDrawerViewTransition = ViewTransition(recyclerView, tip)
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        val decoration = LinearDividerItemDecoration(
            LinearDividerItemDecoration.VERTICAL,
            theme.resolveColor(R.attr.dividerColor),
            LayoutUtils.dp2pix(requireContext(), 1f),
        )
        decoration.setShowLastDivider(true)
        recyclerView.addItemDecoration(decoration)
        val qsDrawerAdapter = QsDrawerAdapter(inflater)
        savedAdapter = qsDrawerAdapter
        mQuickSearchList = mutableListOf()
        qsDrawerAdapter.setHasStableIds(true)
        recyclerView.adapter = qsDrawerAdapter
        if (mIsTopList) {
            updateDrawerView(false)
        } else {
            mItemTouchHelper = ItemTouchHelper(GalleryListQSItemTouchHelperCallback(qsDrawerAdapter))
            mItemTouchHelper!!.attachToRecyclerView(recyclerView)
            qsDrawerAdapter.submit(SavedSearches.shared.load(), reload = false)
        }
        tip.setText(R.string.quick_search_tip)
        toolbar.setTitle(if (mIsTopList) R.string.toplist else R.string.quick_search)
        if (!mIsTopList) toolbar.inflateMenu(R.menu.drawer_gallery_list)
        toolbar.setOnMenuItemClickListener { item: MenuItem ->
            when (item.itemId) {
                R.id.action_add -> if (!qsDrawerAdapter.busy) showAddQuickSearchDialog(qsDrawerAdapter)
                R.id.action_help -> showQuickSearchTipDialog()
            }
            true
        }
        return view
    }

    private fun checkDoubleClickExit(): Boolean {
        if (stackIndex != 0) {
            return false
        }
        val time = System.currentTimeMillis()
        return if (time - mPressBackTime > BACK_PRESSED_INTERVAL) {
            // It is the last scene
            mPressBackTime = time
            showTip(R.string.press_twice_exit, LENGTH_SHORT)
            true
        } else {
            false
        }
    }

    override fun onBackPressed() {
        if (null != mFabLayout && mFabLayout!!.isExpanded) {
            mFabLayout!!.close()
            return
        }
        var handle = false
        when (mState) {
            STATE_NORMAL -> handle = checkDoubleClickExit()
            STATE_SIMPLE_SEARCH, STATE_SEARCH -> {
                setState(STATE_NORMAL)
                handle = true
            }
            STATE_SEARCH_SHOW_LIST -> {
                setState(STATE_SEARCH)
                handle = true
            }
        }
        if (!handle) {
            finish()
        }
    }

    fun onItemClick(view: View, position: Int) {
        if (null == mHelper || null == mRecyclerView) {
            return
        }
        val gi = mHelper!!.visibleAt(position) ?: return
        val args = Bundle()
        args.putString(GalleryDetailScene.KEY_ACTION, GalleryDetailScene.ACTION_GALLERY_INFO)
        args.putParcelable(GalleryDetailScene.KEY_GALLERY_INFO, gi)
        val announcer = Announcer(GalleryDetailScene::class.java).setArgs(args)
        view.findViewById<View>(R.id.thumb)?.let {
            announcer.setTranHelper(EnterGalleryDetailTransaction(it))
        }
        startScene(announcer)
    }

    override fun onClick(v: View) {
        if (STATE_NORMAL != mState && null != mSearchBar) {
            mSearchBar!!.applySearch()
            hideSoftInput()
        }
    }

    private fun showGoToDialog() {
        val context = context
        if (null == context || null == mHelper) {
            return
        }
        if (mIsTopList) {
            val page = mHelper!!.pageForTop + 1
            val pages = mHelper!!.pages
            val hint = getString(R.string.go_to_hint, page, pages)
            val builder = EditTextDialogBuilder(context, null, hint)
            builder.editText.inputType =
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            val dialog = builder.setTitle(R.string.go_to)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val text = builder.text.trim { it <= ' ' }
                val goTo: Int = try {
                    text.toInt() - 1
                } catch (_: NumberFormatException) {
                    builder.setError(getString(R.string.error_invalid_number))
                    return@setOnClickListener
                }
                if (goTo < 0 || goTo >= pages) {
                    builder.setError(getString(R.string.error_out_of_range))
                    return@setOnClickListener
                }
                builder.setError(null)
                mHelper!!.goTo(goTo)
                dialog.dismiss()
            }
        } else {
            val initial = LocalDate(2007, 3, 21)
            val yesterday = Clock.System.todayIn(TimeZone.UTC).minus(1, DateTimeUnit.DAY)
            val initialMillis = initial.toEpochMillis()
            val yesterdayMillis = yesterday.toEpochMillis()
            val listValidators = ArrayList<DateValidator>()
            listValidators.add(DateValidatorPointForward.from(initialMillis))
            listValidators.add(DateValidatorPointBackward.before(yesterdayMillis))
            val constraintsBuilder = CalendarConstraints.Builder()
                .setStart(initialMillis)
                .setEnd(yesterdayMillis)
                .setValidator(CompositeDateValidator.allOf(listValidators))
            val datePicker = MaterialDatePicker.Builder.datePicker()
                .setCalendarConstraints(constraintsBuilder.build())
                .setTitleText(R.string.go_to)
                .setSelection(yesterdayMillis)
                .build()
            datePicker.show(requireActivity().supportFragmentManager, "date-picker")
            datePicker.addOnPositiveButtonClickListener { v: Long? ->
                mHelper!!.goTo(
                    v!!,
                    true,
                )
            }
        }
    }

    private fun showGidDialog() {
        val context = context
        if (null == context || null == mHelper) {
            return
        }
        val builder = EditTextDialogBuilder(context, null, getString(R.string.go_to_gid))
        val dialog = builder.setTitle(R.string.go_to)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            var text = builder.text.trim { it <= ' ' }
            if (TextUtils.isEmpty(text)) text = "0"
            val goTo: Int = try {
                text.toInt() + 1
            } catch (_: NumberFormatException) {
                builder.setError(getString(R.string.error_invalid_number))
                return@setOnClickListener
            }
            if (goTo < 1) {
                builder.setError(getString(R.string.error_out_of_range))
                return@setOnClickListener
            }
            builder.setError(null)
            mHelper!!.goTo(goTo.toString(), goTo != 1)
            dialog.dismiss()
        }
    }

    private fun runPageTool(id: Int) {
        val helper = mHelper ?: return
        when (id) {
            R.id.tool_drawer -> openDrawer(GravityCompat.END)
            R.id.tool_date -> if (!mIsTopList || helper.canGoTo()) showGoToDialog()
            R.id.tool_last -> showGidDialog()
            R.id.tool_refresh -> helper.refresh()
        }
    }

    private fun onExpand(expanded: Boolean) {
        if (expanded) {
            setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START)
            setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.END)
        } else {
            setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.START)
            setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.END)
        }
    }

    fun onItemLongClick(position: Int): Boolean {
        val context = context
        val activity = mainActivity
        if (null == context || null == activity || null == mHelper) {
            return false
        }
        val gi = mHelper!!.visibleAt(position) ?: return true
        val downloaded = mDownloadManager.getDownloadState(gi.gid) != DownloadInfo.STATE_INVALID
        val favourited = gi.favoriteSlot != -2
        val items = if (downloaded) {
            arrayOf<CharSequence>(
                context.getString(R.string.read),
                context.getString(R.string.delete_downloads),
                context.getString(if (favourited) R.string.remove_from_favourites else R.string.add_to_favourites),
                context.getString(R.string.download_move_dialog_title),
            )
        } else {
            arrayOf<CharSequence>(
                context.getString(R.string.read),
                context.getString(R.string.download),
                context.getString(if (favourited) R.string.remove_from_favourites else R.string.add_to_favourites),
            )
        }
        val icons = if (downloaded) {
            intArrayOf(
                R.drawable.v_book_open_x24,
                R.drawable.v_delete_x24,
                if (favourited) R.drawable.v_heart_broken_x24 else R.drawable.v_heart_x24,
                R.drawable.v_folder_move_x24,
            )
        } else {
            intArrayOf(
                R.drawable.v_book_open_x24,
                R.drawable.v_download_x24,
                if (favourited) R.drawable.v_heart_broken_x24 else R.drawable.v_heart_x24,
            )
        }
        val searches = buildList {
            gi.cardArtist?.let {
                add(getString(R.string.search_card_artist, it) to ListUrlBuilder(mode = ListUrlBuilder.MODE_TAG, mKeyword = "artist:$it"))
            }
            gi.cardUploader?.let {
                add(getString(R.string.search_card_uploader, it) to ListUrlBuilder(mode = ListUrlBuilder.MODE_UPLOADER, mKeyword = it))
            }
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(EhUtils.getSuitableTitle(gi))
            .setAdapter(
                SelectItemWithIconAdapter(
                    context,
                    items + searches.map { it.first },
                    icons + IntArray(searches.size) { R.drawable.v_magnify_x24 },
                ),
            ) { _: DialogInterface?, which: Int ->
                if (which >= items.size) {
                    val query = searches[which - items.size].second
                    startScene(getStartAnnouncer(query).apply { reuseTop = false })
                    return@setAdapter
                }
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
                    3 -> {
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

    private fun showActionFab() {
        if (null != mFabLayout && STATE_NORMAL == mState && !mShowActionFab) {
            mShowActionFab = true
            val fab: View? = mFabLayout!!.primaryFab
            fabAnimator?.cancel()
            fab!!.visibility = View.VISIBLE
            fab.rotation = -45.0f
            fabAnimator = fab.animate().scaleX(1.0f).scaleY(1.0f).rotation(0.0f).setListener(null)
                .setDuration(ANIMATE_TIME).setStartDelay(0L)
                .setInterpolator(AnimationUtils.FAST_SLOW_INTERPOLATOR)
            fabAnimator!!.start()
        }
    }

    private fun hideActionFab() {
        if (mFabLayout?.isExpanded == true) return
        if (null != mFabLayout && STATE_NORMAL == mState && mShowActionFab) {
            mShowActionFab = false
            val fab: View? = mFabLayout!!.primaryFab
            fabAnimator?.cancel()
            fabAnimator =
                fab!!.animate().scaleX(0.0f).scaleY(0.0f).setListener(mActionFabAnimatorListener)
                    .setDuration(ANIMATE_TIME).setStartDelay(0L)
                    .setInterpolator(AnimationUtils.SLOW_FAST_INTERPOLATOR)
            fabAnimator!!.start()
        }
    }

    private fun selectSearchFab(animation: Boolean) {
        if (null == mFabLayout || null == mSearchFab) {
            return
        }
        mShowActionFab = false
        if (animation) {
            val fab: View? = mFabLayout!!.primaryFab
            val delay: Long
            if (View.INVISIBLE == fab!!.visibility) {
                delay = 0L
            } else {
                delay = ANIMATE_TIME
                mFabLayout!!.close()
                fab.animate().scaleX(0.0f).scaleY(0.0f).setListener(mActionFabAnimatorListener)
                    .setDuration(ANIMATE_TIME).setStartDelay(0L)
                    .setInterpolator(AnimationUtils.SLOW_FAST_INTERPOLATOR).start()
            }
            mSearchFab!!.visibility = View.VISIBLE
            mSearchFab!!.rotation = -45.0f
            mSearchFab!!.animate().scaleX(1.0f).scaleY(1.0f).rotation(0.0f).setListener(null)
                .setDuration(ANIMATE_TIME).setStartDelay(delay)
                .setInterpolator(AnimationUtils.FAST_SLOW_INTERPOLATOR).start()
        } else {
            mFabLayout!!.close()
            val fab = mFabLayout!!.primaryFab
            fab.visibility = View.INVISIBLE
            fab.scaleX = 0.0f
            fab.scaleY = 0.0f
            mSearchFab!!.visibility = View.VISIBLE
            mSearchFab!!.scaleX = 1.0f
            mSearchFab!!.scaleY = 1.0f
        }
    }

    private fun selectActionFab(animation: Boolean) {
        if (null == mFabLayout || null == mSearchFab) {
            return
        }
        mShowActionFab = true
        if (animation) {
            val delay: Long
            if (View.INVISIBLE == mSearchFab!!.visibility) {
                delay = 0L
            } else {
                delay = ANIMATE_TIME
                mSearchFab!!.animate().scaleX(0.0f).scaleY(0.0f)
                    .setListener(mSearchFabAnimatorListener)
                    .setDuration(ANIMATE_TIME).setStartDelay(0L)
                    .setInterpolator(AnimationUtils.SLOW_FAST_INTERPOLATOR).start()
            }
            val fab: View? = mFabLayout!!.primaryFab
            fab!!.visibility = View.VISIBLE
            fab.rotation = -45.0f
            fab.animate().scaleX(1.0f).scaleY(1.0f).rotation(0.0f).setListener(null)
                .setDuration(ANIMATE_TIME).setStartDelay(delay)
                .setInterpolator(AnimationUtils.FAST_SLOW_INTERPOLATOR).start()
        } else {
            mFabLayout!!.close()
            val fab = mFabLayout!!.primaryFab
            fab.visibility = View.VISIBLE
            fab.scaleX = 1.0f
            fab.scaleY = 1.0f
            mSearchFab!!.visibility = View.INVISIBLE
            mSearchFab!!.scaleX = 0.0f
            mSearchFab!!.scaleY = 0.0f
        }
    }

    private fun setState(@State state: Int) {
        setState(state, true)
    }

    @SuppressLint("SwitchIntDef")
    private fun setState(@State state: Int, animation: Boolean) {
        if (null == mSearchBar || null == mSearchBarMover || null == mViewTransition || null == mSearchLayout) {
            return
        }
        if (mState != state) {
            val oldState = mState
            mState = state
            mHelper?.updatePaging()
            when (oldState) {
                STATE_NORMAL -> when (state) {
                    STATE_SIMPLE_SEARCH -> {
                        mSearchBar!!.setState(SearchBar.STATE_SEARCH_LIST, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                        selectSearchFab(animation)
                    }
                    STATE_SEARCH -> {
                        mViewTransition!!.showView(1, animation)
                        mSearchLayout!!.scrollSearchContainerToTop()
                        mSearchBar!!.setState(SearchBar.STATE_SEARCH, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                        selectSearchFab(animation)
                    }
                    STATE_SEARCH_SHOW_LIST -> {
                        mViewTransition!!.showView(1, animation)
                        mSearchLayout!!.scrollSearchContainerToTop()
                        mSearchBar!!.setState(SearchBar.STATE_SEARCH_LIST, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                        selectSearchFab(animation)
                    }
                }
                STATE_SIMPLE_SEARCH -> when (state) {
                    STATE_NORMAL -> {
                        mSearchBar!!.setState(SearchBar.STATE_NORMAL, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                        selectActionFab(animation)
                    }
                    STATE_SEARCH -> {
                        mViewTransition!!.showView(1, animation)
                        mSearchLayout!!.scrollSearchContainerToTop()
                        mSearchBar!!.setState(SearchBar.STATE_SEARCH, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                    }
                    STATE_SEARCH_SHOW_LIST -> {
                        mViewTransition!!.showView(1, animation)
                        mSearchLayout!!.scrollSearchContainerToTop()
                        mSearchBar!!.setState(SearchBar.STATE_SEARCH_LIST, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                    }
                }
                STATE_SEARCH -> when (state) {
                    STATE_NORMAL -> {
                        mViewTransition!!.showView(0, animation)
                        mSearchBar!!.setState(SearchBar.STATE_NORMAL, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                        selectActionFab(animation)
                    }
                    STATE_SIMPLE_SEARCH -> {
                        mViewTransition!!.showView(0, animation)
                        mSearchBar!!.setState(SearchBar.STATE_SEARCH_LIST, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                    }
                    STATE_SEARCH_SHOW_LIST -> {
                        mSearchBar!!.setState(SearchBar.STATE_SEARCH_LIST, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                    }
                }
                STATE_SEARCH_SHOW_LIST -> when (state) {
                    STATE_NORMAL -> {
                        mViewTransition!!.showView(0, animation)
                        mSearchBar!!.setState(SearchBar.STATE_NORMAL, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                        selectActionFab(animation)
                    }
                    STATE_SIMPLE_SEARCH -> {
                        mViewTransition!!.showView(0, animation)
                        mSearchBar!!.setState(SearchBar.STATE_SEARCH_LIST, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                    }
                    STATE_SEARCH -> {
                        mSearchBar!!.setState(SearchBar.STATE_SEARCH, animation)
                        mSearchBarMover!!.returnSearchBarPosition()
                    }
                }
            }
        }
    }

    override fun onClickTitle() {
        if (mState == STATE_NORMAL) {
            setState(STATE_SIMPLE_SEARCH)
        }
    }

    override fun onClickLeftIcon() {
        if (null == mSearchBar) {
            return
        }
        if (mSearchBar!!.getState() == SearchBar.STATE_NORMAL) {
            toggleDrawer(GravityCompat.START)
        } else {
            setState(STATE_NORMAL)
        }
    }

    private fun applyFilters(selected: ListUrlBuilder) {
        if (selected.equalsQuickSearch(mUrlBuilder.toQuickSearch())) return
        if (mUrlBuilder.advanceSearch == 0 && selected.advanceSearch == -1 &&
            selected.copy(advanceSearch = 0).equalsQuickSearch(mUrlBuilder.toQuickSearch())) return
        selected.setIndex(null)
        selected.setJumpTo(null)
        mUrlBuilder = selected
        onUpdateUrlBuilder()
        mHelper?.refresh()
    }

    override fun onClickRightIcon() {
        if (null == mSearchBar) {
            return
        }
        if (mSearchBar!!.getState() == SearchBar.STATE_NORMAL) {
            if (!mUrlBuilder.supportsFilters) {
                mSearchLayout?.editFilters(ListUrlBuilder())
                setState(STATE_SEARCH)
                return
            }
            filters = QuickFilters(mSearchBar!!.context, mUrlBuilder).apply {
                val hide = panel.findViewById<CheckBox>(R.id.hide_finished)
                if (canHide) {
                    hide.visibility = View.VISIBLE
                    hide.isChecked = hiding
                }
                onApply = { selected ->
                    if (canHide && hide.isChecked != hiding) setHiding(hide.isChecked)
                    applyFilters(selected)
                }
                onAdvanced = { selected ->
                    mSearchBar?.setText(selected.keyword.orEmpty())
                    mSearchLayout?.editFilters(selected)
                    setState(STATE_SEARCH)
                }
                setOnDismissListener { if (filters === this) filters = null }
                show()
            }
        } else {
            if (mSearchBar!!.getEditText().length() == 0) {
                setState(STATE_NORMAL)
            } else {
                // Clear
                mSearchBar!!.setText("")
            }
        }
    }

    override fun onSearchEditTextClick() {
        if (mState == STATE_SEARCH) {
            setState(STATE_SEARCH_SHOW_LIST)
        }
    }

    override fun onApplySearch(query: String) {
        if (null == mHelper || null == mSearchLayout) {
            return
        }
        if (mState == STATE_SEARCH || mState == STATE_SEARCH_SHOW_LIST) {
            try {
                val draft = ListUrlBuilder()
                mSearchLayout!!.formatListUrlBuilder(draft, query)
                mUrlBuilder = draft
            } catch (e: EhException) {
                showTip(e.message, LENGTH_LONG)
                return
            }
        } else {
            mUrlBuilder = mUrlBuilder.withKeyword(query)
        }
        onUpdateUrlBuilder()
        mHelper!!.refresh()
        setState(STATE_NORMAL)
    }

    override fun onSearchEditTextBackPressed() {
        onBackPressed()
    }

    override fun onReceiveContent(uri: Uri?) {
        if (null == mSearchLayout || null == uri) {
            return
        }
        mSearchLayout!!.setSearchMode(SearchLayout.SEARCH_MODE_IMAGE)
        mSearchLayout!!.setImageUri(uri)
        setState(STATE_SEARCH)
    }

    override fun onStartDragHandler() {
        // Lock right drawer
        setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.END)
    }

    override fun onEndDragHandler() {
        // Restore right drawer
        setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.END)
        if (null != mSearchBarMover) {
            mSearchBarMover!!.returnSearchBarPosition()
        }
    }

    override fun onStateChange(searchBar: SearchBar, newState: Int, oldState: Int, animation: Boolean) {
        updateLayoutButton(searchBar, newState)
        if (null == mLeftDrawable) {
            return
        }

        when (oldState) {
            SearchBar.STATE_NORMAL -> {
                mLeftDrawable!!.setArrow(if (animation) ANIMATE_TIME else 0)
            }
            SearchBar.STATE_SEARCH, SearchBar.STATE_SEARCH_LIST -> if (newState == SearchBar.STATE_NORMAL) {
                mLeftDrawable!!.setMenu(if (animation) ANIMATE_TIME else 0)
            }
        }

        if (newState == STATE_NORMAL || newState == STATE_SIMPLE_SEARCH) {
            setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.START)
            setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.END)
        } else {
            setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START)
            setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.END)
        }
    }

    override fun onChangeSearchMode() {
        if (null != mSearchBarMover) {
            mSearchBarMover!!.showSearchBar()
        }
    }

    override fun onSelectImage() {
        val builder = PickVisualMediaRequest.Builder()
        builder.setMediaType(ImageOnly)
        selectImageLauncher.launch(builder.build())
    }

    // SearchBarMover.Helper
    override fun isValidView(recyclerView: RecyclerView): Boolean = (mState == STATE_NORMAL && recyclerView == mRecyclerView) ||
        (mState == STATE_SEARCH && recyclerView == mSearchLayout)

    // SearchBarMover.Helper
    override fun getValidRecyclerView(): RecyclerView? = if (mState == STATE_NORMAL || mState == STATE_SIMPLE_SEARCH) {
        mRecyclerView
    } else {
        mSearchLayout
    }

    // SearchBarMover.Helper
    override fun forceShowSearchBar(): Boolean = mState == STATE_SIMPLE_SEARCH || mState == STATE_SEARCH_SHOW_LIST

    internal fun onGetGalleryListSuccess(result: GalleryListParser.Result, taskId: Int) {
        if (mHelper != null && mHelper!!.isCurrentTask(taskId)) {
            val emptyString =
                getString(if (mUrlBuilder.mode == MODE_SUBSCRIPTION && result.noWatchedTags) R.string.gallery_list_empty_hit_subscription else R.string.gallery_list_empty_hit)
            mHelper!!.setEmptyString(emptyString)
            if (mIsTopList) {
                mHelper!!.onGetPageData(
                    taskId,
                    result.pages,
                    result.nextPage,
                    null,
                    null,
                    result.galleryInfoList,
                )
            } else {
                mHelper!!.onGetPageData(
                    taskId,
                    0,
                    0,
                    result.prev,
                    result.next,
                    result.galleryInfoList,
                )
            }
        }
    }

    private fun onGetGalleryListFailure(e: Exception, taskId: Int) {
        if (mHelper != null && mHelper!!.isCurrentTask(taskId)) {
            mHelper!!.failed()
            mHelper!!.onGetException(taskId, e)
        }
    }

    @IntDef(STATE_NORMAL, STATE_SIMPLE_SEARCH, STATE_SEARCH, STATE_SEARCH_SHOW_LIST)
    @Retention(AnnotationRetention.SOURCE)
    private annotation class State
    private inner class GetGalleryListListener(
        context: Context,
        private val mTaskId: Int,
    ) : EhCallback<GalleryListScene, GalleryListParser.Result>(context) {
        override fun onSuccess(result: GalleryListParser.Result) {
            val scene = this@GalleryListScene
            scene.onGetGalleryListSuccess(result, mTaskId)
        }

        override fun onFailure(e: Exception) {
            val scene = this@GalleryListScene
            scene.onGetGalleryListFailure(e, mTaskId)
        }

        override fun onCancel() {}
    }

    private class AddToFavoriteListener(context: Context) : EhCallback<GalleryListScene, Unit>(context) {
        override fun onSuccess(result: Unit) {
            showTip(R.string.add_to_favorite_success, LENGTH_SHORT)
        }

        override fun onFailure(e: Exception) {
            showTip(R.string.add_to_favorite_failure, LENGTH_LONG)
        }

        override fun onCancel() {}
    }

    private class RemoveFromFavoriteListener(context: Context, private val info: GalleryInfo) : EhCallback<GalleryListScene, Unit>(context) {
        override fun onSuccess(result: Unit) {
            showTip(CommonOperations.removalSuccess(info), LENGTH_SHORT)
        }

        override fun onFailure(e: Exception) {
            showTip(CommonOperations.removalFailure(e), LENGTH_LONG)
        }

        override fun onCancel() {}
    }

    @SuppressLint("ClickableViewAccessibility")
    private inner class QsDrawerHolder(
        itemView: View,
    ) : RecyclerView.ViewHolder(itemView) {
        val key: TextView = itemView.findViewById(R.id.tv_key)
        val summary: TextView = itemView.findViewById(R.id.saved_conditions)
        val option: ImageView = ViewUtils.`$$`(itemView, R.id.iv_option) as ImageView

        init {
            option.setOnLongClickListener {
                if (bindingAdapter !== savedAdapter || savedAdapter?.busy != false ||
                    bindingAdapterPosition == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                mItemTouchHelper?.startDrag(this)
                true
            }
        }

    }

    private inner class MoveDialogHelper(
        private val mLabels: Array<String>,
        private val mGi: GalleryInfo,
    ) : DialogInterface.OnClickListener {
        override fun onClick(dialog: DialogInterface, which: Int) {
            // Cancel check mode
            context ?: return
            mRecyclerView?.outOfCustomChoiceMode()
            val downloadInfo = mDownloadManager.getDownloadInfo(mGi.gid) ?: return
            val label = if (which == 0) null else mLabels[which]
            // DownloadManager Actions
            mDownloadManager.changeLabel(listOf(downloadInfo), label)
        }
    }

    private inner class QsDrawerAdapter(private val mInflater: LayoutInflater) : RecyclerView.Adapter<QsDrawerHolder>() {
        var busy = false
            private set

        fun submit(command: kotlinx.coroutines.Deferred<List<QuickSearch>>, reload: Boolean = true) {
            busy = true
            lifecycleScope.launch {
                try {
                    val rows = command.await()
                    if (savedAdapter !== this@QsDrawerAdapter) return@launch
                    mQuickSearchList = rows.toMutableList()
                    notifyDataSetChanged()
                    updateDrawerView(reload)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (savedAdapter !== this@QsDrawerAdapter) return@launch
                    showTip(R.string.saved_failure, LENGTH_LONG)
                    if (reload) submit(SavedSearches.shared.load(), reload = false) else busy = false
                    return@launch
                }
                busy = false
            }
        }

        fun move(from: Int, to: Int): Boolean {
            if (busy || savedAdapter !== this || from == to || from !in mQuickSearchList.indices ||
                to !in mQuickSearchList.indices) return false
            mQuickSearchList.add(to, mQuickSearchList.removeAt(from))
            notifyItemMoved(from, to)
            orderChanged = true
            return true
        }

        fun persistOrder() {
            if (!orderChanged || savedAdapter !== this) return
            orderChanged = false
            submit(SavedSearches.shared.reorder(mQuickSearchList.map { requireNotNull(it.id) }))
        }

        private fun options(holder: QsDrawerHolder): Boolean {
            if (busy || savedAdapter !== this) return false
            val index = holder.bindingAdapterPosition
            val row = mQuickSearchList.getOrNull(index) ?: return false
            val popup = PopupMenu(requireContext(), holder.option)
            popup.inflate(R.menu.quicksearch_option)
            popup.menu.findItem(R.id.menu_qs_up).isEnabled = index > 0
            popup.menu.findItem(R.id.menu_qs_down).isEnabled = index < mQuickSearchList.lastIndex
            popup.setOnMenuItemClickListener { item ->
                if (savedAdapter !== this || busy) return@setOnMenuItemClickListener false
                val current = mQuickSearchList.indexOfFirst { it.id == row.id }
                if (current == -1) return@setOnMenuItemClickListener false
                when (item.itemId) {
                    R.id.menu_qs_up, R.id.menu_qs_down -> {
                        move(current, current + if (item.itemId == R.id.menu_qs_up) -1 else 1)
                        persistOrder()
                    }
                    R.id.menu_qs_remove -> MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.delete_quick_search_title)
                        .setMessage(getString(R.string.delete_quick_search_message, row.displayName()))
                        .setPositiveButton(R.string.delete) { _, _ ->
                            if (savedAdapter === this && !busy) submit(SavedSearches.shared.remove(row))
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    else -> return@setOnMenuItemClickListener false
                }
                true
            }
            popup.show()
            return true
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QsDrawerHolder {
            val holder = QsDrawerHolder(mInflater.inflate(R.layout.item_saved_search, parent, false))
            if (!mIsTopList) {
                holder.itemView.setOnClickListener {
                    if (mHelper == null || savedAdapter !== this || busy) return@setOnClickListener
                    val row = mQuickSearchList.getOrNull(holder.bindingAdapterPosition) ?: return@setOnClickListener
                    mUrlBuilder.set(row)
                    onUpdateUrlBuilder()
                    mHelper!!.goTo(row.savedCursor(), true)
                    setState(STATE_NORMAL)
                    closeDrawer(GravityCompat.END)
                }
                holder.itemView.setOnLongClickListener { options(holder) }
                holder.option.setOnClickListener { options(holder) }
            } else {
                val keywords = intArrayOf(15, 13, 12, 11)
                holder.itemView.setOnClickListener {
                    if (mHelper == null || savedAdapter !== this) return@setOnClickListener
                    val keyword = keywords.getOrNull(holder.bindingAdapterPosition)?.toString() ?: return@setOnClickListener
                    Settings.putDefaultTopList(keyword)
                    mUrlBuilder.keyword = keyword
                    onUpdateUrlBuilder()
                    mHelper!!.refresh()
                    setState(STATE_NORMAL)
                    closeDrawer(GravityCompat.END)
                }
            }
            return holder
        }

        override fun onBindViewHolder(holder: QsDrawerHolder, position: Int) {
            if (!mIsTopList) {
                val row = mQuickSearchList[position]
                holder.key.text = row.displayName()
                val filters = ListUrlBuilder().apply { set(row) }.filterSummary(holder.itemView.context)
                holder.summary.text = listOfNotNull(
                    getString(R.string.saved_location).takeIf { row.savedCursor() != null },
                    filters.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                holder.summary.visibility = if (holder.summary.text.isEmpty()) View.GONE else View.VISIBLE
            } else {
                val toplists = intArrayOf(
                    R.string.toplist_yesterday,
                    R.string.toplist_pastmonth,
                    R.string.toplist_pastyear,
                    R.string.toplist_alltime,
                )
                holder.key.text = getString(toplists[position])
                holder.option.visibility = View.GONE
            }
        }

        override fun getItemId(position: Int): Long = if (mIsTopList) position.toLong() else mQuickSearchList[position].id!!

        override fun getItemCount(): Int = if (mIsTopList) 4 else mQuickSearchList.size
    }

    private abstract inner class UrlSuggestion : Suggestion() {
        override fun getText(textView: TextView): CharSequence? = if (textView.id == android.R.id.text1) {
            getString(R.string.gallery_list_search_bar_open_gallery)
        } else {
            null
        }

        override fun onClick() {
            startScene(createAnnouncer())
            if (mState == STATE_SIMPLE_SEARCH) {
                setState(STATE_NORMAL)
            } else if (mState == STATE_SEARCH_SHOW_LIST) {
                setState(STATE_SEARCH)
            }
        }

        abstract fun createAnnouncer(): Announcer
    }

    private inner class GalleryDetailUrlSuggestion(
        private val mGid: Long,
        private val mToken: String,
    ) : UrlSuggestion() {
        override fun createAnnouncer(): Announcer {
            val args = Bundle()
            args.putString(GalleryDetailScene.KEY_ACTION, GalleryDetailScene.ACTION_GID_TOKEN)
            args.putLong(GalleryDetailScene.KEY_GID, mGid)
            args.putString(GalleryDetailScene.KEY_TOKEN, mToken)
            return Announcer(GalleryDetailScene::class.java).setArgs(args)
        }
    }

    private inner class GalleryPageUrlSuggestion(
        private val mGid: Long,
        private val mPToken: String,
        private val mPage: Int,
    ) : UrlSuggestion() {
        override fun createAnnouncer(): Announcer {
            val args = Bundle()
            args.putString(ProgressScene.KEY_ACTION, ProgressScene.ACTION_GALLERY_TOKEN)
            args.putLong(ProgressScene.KEY_GID, mGid)
            args.putString(ProgressScene.KEY_PTOKEN, mPToken)
            args.putInt(ProgressScene.KEY_PAGE, mPage)
            return Announcer(ProgressScene::class.java).setArgs(args)
        }
    }

    private inner class GalleryListAdapter(
        inflater: LayoutInflater,
        resources: Resources,
        recyclerView: RecyclerView,
        type: Int,
    ) : GalleryAdapter(inflater, resources, recyclerView, type, true) {
        override fun getItemCount(): Int = mHelper?.visibleRows?.size ?: 0

        override fun onItemClick(view: View, position: Int) {
            this@GalleryListScene.onItemClick(view, position)
        }

        override fun onItemLongClick(view: View, position: Int): Boolean = this@GalleryListScene.onItemLongClick(position)

        override fun getDataAt(position: Int): GalleryInfo? = mHelper?.visibleAt(position)
    }

    internal var requestPage: (String, Int) -> Unit = { url, taskId ->
        val request = EhRequest()
        request.setMethod(EhClient.METHOD_GET_GALLERY_LIST)
        request.setCallback(GetGalleryListListener(requireContext(), taskId))
        request.setArgs(url)
        request.enqueue(this)
    }

    private inner class GalleryListHelper : GalleryInfoContentHelper(), DefaultLifecycleObserver {
        private var pendingPage: Page? = null
        private var recovering: Recovery? = null
        private var plannedRecovery: Recovery? = null
        private var restoredWindow = false
        val requested get() = pendingPage != null
        private var loading = false
        private var observation: Job? = null
        private var started = false
        private var projection: List<GalleryInfo?>? = null
        private var changingRows = false
        private var manualNext = false
        var waitingForMarks = false
            private set
        val visibleRows get() = projection ?: data
        fun visibleAt(position: Int) = visibleRows.getOrNull(position)
        override val projectedRows get() = hiding || recovering != null
        // A background save can be followed by a normal resume on the same view.
        override val keepRequestOnSave get() = recovering != null

        fun openEntry() {
            val builder = mUrlBuilder
            val cursor = builder.index
            val next = builder.isNext
            val seek = builder.seek
            builder.setIndex(null)
            builder.setJumpTo(null)
            if (cursor == null && seek == null) {
                firstRefresh()
            } else {
                jumpTo = seek
                reloadPage(if (mIsTopList) seek?.toIntOrNull() ?: 0 else 0, cursor, next)
                jumpTo = null
            }
        }

        override fun prepareRows(type: Int, rows: List<GalleryInfo?>): List<GalleryInfo?> {
            val ids = HashSet<Long>()
            if (type == TYPE_PRE_PAGE || type == TYPE_PRE_PAGE_KEEP_POS || type == TYPE_NEXT_PAGE || type == TYPE_NEXT_PAGE_KEEP_POS) {
                data.mapNotNullTo(ids) { it?.gid }
            }
            val unique = rows.filter { it != null && ids.add(it.gid) }
            manualNext = unique.isEmpty()
            return unique
        }

        override fun allowAutoPage(dy: Int): Boolean {
            if (loading || changingRows || manualNext) return false
            // Layout and offset correction can dispatch scroll callbacks at the last row.
            if (restoredWindow && mRecyclerView?.scrollState == RecyclerView.SCROLL_STATE_IDLE) return false
            if (hiding) return dy > 0 && mRecyclerView?.scrollState != RecyclerView.SCROLL_STATE_IDLE
            return !mUrlBuilder.supportsFilters || dy > 0 || mRecyclerView?.canScrollVertically(-1) == true
        }

        fun step(next: Boolean) {
            if (!loading) loadAdjacent(next)
        }

        fun failed() {
            recovering = null
            loading = false
            updatePaging()
        }

        fun updatePaging() {
            val root = view ?: return
            val list = mRecyclerView ?: return
            val ready = !loading && !waitingForMarks && shownViewIndex != 1 && mState == STATE_NORMAL
            val empty = visibleRows.isEmpty()
            val atEnd = !list.canScrollVertically(1)
            val manual = ready && (empty || atEnd && (hiding || manualNext || restoredWindow || !list.canScrollVertically(-1)))
            fun show(id: Int, visible: Boolean) {
                root.findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
            }
            show(R.id.show_finished_results, ready && hiding && empty && data.isNotEmpty() && shownViewIndex == 0)
            show(R.id.results_next, manual && mNext != null)
            show(R.id.results_prev, ready && empty && mPrev != null)
        }

        override fun onStart(owner: LifecycleOwner) {
            started = true
            updateProjection()
        }

        override fun onStop(owner: LifecycleOwner) {
            started = false
            observation?.cancel()
            observation = null
        }

        // The page cache and dividers always use unfiltered positions. Only the adapter
        // and its click targets see the projection. Hidden IDs remain observed for resets.
        fun updateProjection(rowsChanged: Boolean = false) {
            val needsObservation = started && hiding && observation == null && data.isNotEmpty()
            if (!rowsChanged && !needsObservation && hiding == (projection != null)) return
            val anchor = returnAnchor ?: visibleAnchor()
            observation?.cancel()
            observation = null
            waitingForMarks = false
            updateFilterPadding()
            mSearchBar?.let { updateLayoutButton(it, it.getState()) }
            if (!hiding || data.isEmpty()) {
                if (!rowsChanged) applyProjection(if (hiding) emptyList() else null, anchor)
                updatePaging()
                return
            }
            waitingForMarks = true
            val rows = data.toList()
            if (projection == null) projection = rows
            updatePaging()
            if (!started) return
            val ids = rows.mapNotNull { it?.gid }
            observation = viewLifecycleOwner.lifecycleScope.launch {
                val flows = ids.chunked(900).map { ehDatabase.historyDao().finishedIds(it) }
                combine(flows) { groups -> groups.flatMapTo(HashSet()) { it } }
                    .distinctUntilChanged()
                    .collect { finished ->
                        if (this@GalleryListHelper !== mHelper || !hiding) return@collect
                        // The user may have scrolled since the first Room query was started.
                        val current = returnAnchor ?: visibleAnchor() ?: anchor.takeIf { waitingForMarks }
                        waitingForMarks = false
                        applyProjection(rows.filterNot { it?.gid in finished }, current)
                        updatePaging()
                    }
            }
        }

        private fun applyProjection(filtered: List<GalleryInfo?>?, anchor: Anchor?) {
            val previous = visibleRows
            val next = filtered ?: data
            projection = filtered
            if (previous == next) {
                if (returnAnchor != null) positionAt(returnAnchor)
                return
            }
            // Filtering and page extension preserve source order.
            mAdapter?.let { adapter ->
                DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                    override fun getOldListSize() = previous.size
                    override fun getNewListSize() = next.size
                    override fun areItemsTheSame(i: Int, j: Int) = previous[i]?.gid == next[j]?.gid
                    override fun areContentsTheSame(i: Int, j: Int) = previous[i] === next[j]
                }, false).dispatchUpdatesTo(adapter)
            }
            val moved = anchor != null && visibleAt(anchor.position)?.gid != anchor.gid
            positionAt(if (moved || returnAnchor != null) anchor else null)
        }

        private fun positionAt(anchor: Anchor?) {
            val list = mRecyclerView ?: return
            changingRows = true
            list.doOnPreDraw { changingRows = false; updatePaging() }
            returnAnchor = null
            if (anchor == null || visibleRows.isEmpty() || anchor.mode != Settings.listMode) return
            val index = visibleRows.indexOfFirst { it?.gid == anchor.gid }
            // A finished anchor no longer has a visible index. Find its successor in
            // the reloaded page, even if the previous window contained earlier pages.
            val position = if (index != -1) index else {
                val raw = data.indexOfFirst { it?.gid == anchor.gid }
                if (raw < 0) return
                val next = data.asSequence().drop(raw + 1).mapNotNull { it?.gid }.toHashSet()
                visibleRows.indexOfFirst { it?.gid in next }.takeIf { it >= 0 } ?: visibleRows.lastIndex
            }
            LayoutManagerUtils.scrollToPositionWithOffset(list.layoutManager!!, position, anchor.top - list.paddingTop)
            returnAnchor = anchor.copy(position = position, gid = visibleAt(position)!!.gid)
            restoreAnchor()
        }

        override fun saveInstanceState(superState: Parcelable?): Parcelable {
            val state = super.saveInstanceState(superState) as Bundle
            // ContentHelper cancels a pending append when caching a populated window.
            if (!keepRequestOnSave && shownViewIndex == 0 && data.isNotEmpty()) loading = false
            val pending = recovering
            if (pending != null) {
                // The old view may still have no children, or only the first candidate page.
                state.putParcelable(KEY_RECOVERY, pending)
                state.putBoolean(KEY_INTERRUPTED, true)
                return state
            }
            if (shownViewIndex == 1) {
                pendingPage?.let { state.putParcelable(KEY_RECOVERY, Recovery(it, null)) }
                return state
            }
            val anchor = visibleAnchor() ?: returnAnchor
            val raw = anchor?.let { a -> data.indexOfFirst { it?.gid == a.gid } } ?: -1
            val page = when {
                raw >= 0 -> pageTokens[getPageForPosition(raw)]
                visibleRows.isEmpty() -> pageTokens.values.lastOrNull()
                else -> null
            } as? Page
            if (page != null) state.putParcelable(KEY_RECOVERY, Recovery(page, anchor))
            return state
        }

        override fun restoreInstanceState(state: Parcelable): Parcelable? {
            val saved = (state as? Bundle)?.getParcelableCompat<Recovery>(KEY_RECOVERY)
            returnAnchor = saved?.anchor
            val result = super.restoreInstanceState(state)
            if (saved != null && !requested && state.getBoolean(KEY_INTERRUPTED)) {
                resumeRecovery(saved)
            }
            return result
        }

        override fun onRowsLost(state: Bundle) {
            val saved = state.getParcelableCompat<Recovery>(KEY_RECOVERY)
            if (saved == null) firstRefresh() else resumeRecovery(saved)
        }

        private fun resumeRecovery(saved: Recovery) {
            returnAnchor = null
            plannedRecovery = saved
            val page = saved.page
            jumpTo = page.seek
            try {
                reloadPage(if (mIsTopList) page.number else 0, page.index, page.next)
            } finally {
                jumpTo = null
            }
        }

        // Search one adjacent page only when the returned GIDs establish a direction.
        // Ranked, mixed-order and in-range misses stay at the current page's start.
        private fun adjacentTarget(gid: Long): Page? {
            if (!mUrlBuilder.supportsFilters || data.size < 2) return null
            val ids = data.mapNotNull { it?.gid }
            if (ids.size < 2 || (1 until ids.size).any { ids[it - 1] <= ids[it] }) return null
            val next = when {
                gid > ids.first() -> false
                gid < ids.last() -> true
                else -> return null
            }
            val cursor = (if (next) mNext else mPrev) ?: return null
            if (!cursor.matches(Regex("[0-9]+(-[0-9]+)?"))) return null
            return Page(0, cursor, next, null)
        }

        override fun onPageLoaded(type: Int, page: Int) {
            loading = false
            updatePaging()
            if (type == TYPE_REFRESH || type == TYPE_SOMEWHERE) pageTokens.clear()
            val token = pendingPage ?: return
            if (token.next && token.index != null && token.index == mNext) {
                mNext = null
                updatePaging()
            }
            if (!token.next && token.index != null && token.index == mPrev) {
                mPrev = null
                updatePaging()
            }
            pageTokens[page] = token
            val recovery = recovering ?: return
            recovering = null
            val anchor = recovery.anchor
            if (!recovery.lastAttempt) {
                if (size() == 0 && (token.number != 0 || token.index != null || token.seek != null)) {
                    resumeRecovery(Recovery(Page(0, null, true, null), anchor, lastAttempt = true))
                    return
                }
                if (anchor != null && data.none { it?.gid == anchor.gid }) {
                    adjacentTarget(anchor.gid)?.let { target ->
                        plannedRecovery = Recovery(target, anchor, lastAttempt = true)
                        loadAdjacent(target.next)
                        return
                    }
                }
            }
            if (anchor == null || anchor.mode != Settings.listMode) return
            val found = data.any { it?.gid == anchor.gid }
            if (!found) {
                if (type == TYPE_PRE_PAGE_KEEP_POS && data.isNotEmpty()) {
                    val first = pageTokens.keys.maxOrNull()
                    val raw = data.indices.firstOrNull { getPageForPosition(it) == first } ?: return
                    val fallback = Anchor(raw, data[raw]!!.gid, mRecyclerView?.paddingTop ?: 0, anchor.mode)
                    if (waitingForMarks) returnAnchor = fallback else positionAt(fallback)
                }
                return
            }
            if (waitingForMarks) returnAnchor = anchor else positionAt(anchor)
        }

        override fun getPageData(
            taskId: Int,
            type: Int,
            page: Int,
            index: String?,
            isNext: Boolean,
        ) {
            val activity = mainActivity
            if (null == activity || null == mHelper) {
                return
            }
            recovering = plannedRecovery
            plannedRecovery = null
            if (recovering != null) restoredWindow = true
            else if (type == TYPE_REFRESH || type == TYPE_SOMEWHERE) restoredWindow = false
            pendingPage = Page(page, index, isNext, jumpTo)
            mHasFirstRefresh = true
            loading = true
            updatePaging()
            val request = mUrlBuilder
            if (mIsTopList) {
                request.setJumpTo(page.toString())
            } else {
                request.setIndex(index, isNext)
                request.setJumpTo(jumpTo)
            }
            requestPage(request.build(), taskId)
        }

        override val context
            get() = requireContext()

        @SuppressLint("NotifyDataSetChanged")
        override fun notifyDataSetChanged() {
            // Raw page replacement (search, refresh or cache restore), not a mark event.
            projection = if (hiding) emptyList() else null
            mAdapter?.notifyDataSetChanged()
            updateProjection(rowsChanged = true)
        }

        override fun notifyItemRangeInserted(positionStart: Int, itemCount: Int) {
            if (hiding) updateProjection(rowsChanged = true)
            else mAdapter?.notifyItemRangeInserted(positionStart, itemCount)
        }

        override fun onShowView(hiddenView: View, shownView: View) {
            mSearchBarMover?.showSearchBar()
            showActionFab()
        }

        override fun isDuplicate(d1: GalleryInfo?, d2: GalleryInfo?): Boolean = d1?.gid == d2?.gid && d1 != null && d2 != null

        override fun onScrollToPosition(position: Int) {
            if (0 == position) {
                mSearchBarMover?.showSearchBar()
                showActionFab()
            }
        }
    }

    private inner class GalleryListQSItemTouchHelperCallback(private val mAdapter: QsDrawerAdapter) : ItemTouchHelper.Callback() {
        override fun getMovementFlags(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
        ): Int = makeMovementFlags(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        )

        override fun isLongPressDragEnabled(): Boolean = false

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            return mAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
        }

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_IDLE) mAdapter.persistOrder()
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}
    }

    companion object {
        const val KEY_ACTION = "action"
        const val ACTION_HOMEPAGE = "action_homepage"
        const val ACTION_SUBSCRIPTION = "action_subscription"
        const val ACTION_WHATS_HOT = "action_whats_hot"
        const val ACTION_TOP_LIST = "action_top_list"
        const val ACTION_LIST_URL_BUILDER = "action_list_url_builder"
        const val KEY_LIST_URL_BUILDER = "list_url_builder"
        const val KEY_HAS_FIRST_REFRESH = "has_first_refresh"
        private const val KEY_RECOVERY = "gallery_recovery"
        private const val KEY_INTERRUPTED = "gallery_interrupted"
        const val KEY_STATE = "state"
        private const val BACK_PRESSED_INTERVAL = 2000
        private const val STATE_NORMAL = 0
        private const val STATE_SIMPLE_SEARCH = 1
        private const val STATE_SEARCH = 2
        private const val STATE_SEARCH_SHOW_LIST = 3
        private const val ANIMATE_TIME = 300L

        private fun getSuitableTitleForUrlBuilder(
            resources: Resources,
            urlBuilder: ListUrlBuilder,
            appName: Boolean,
        ): String? {
            val keyword = urlBuilder.keyword
            val category = urlBuilder.category
            return if (ListUrlBuilder.MODE_NORMAL == urlBuilder.mode &&
                EhUtils.NONE == category &&
                TextUtils.isEmpty(keyword) &&
                urlBuilder.advanceSearch == -1 &&
                urlBuilder.minRating == -1 &&
                urlBuilder.pageFrom == -1 &&
                urlBuilder.pageTo == -1
            ) {
                resources.getString(if (appName) R.string.app_name else R.string.homepage)
            } else if (MODE_SUBSCRIPTION == urlBuilder.mode &&
                EhUtils.NONE == category &&
                TextUtils.isEmpty(keyword) &&
                urlBuilder.advanceSearch == -1 &&
                urlBuilder.minRating == -1 &&
                urlBuilder.pageFrom == -1 &&
                urlBuilder.pageTo == -1
            ) {
                resources.getString(R.string.subscription)
            } else if (MODE_WHATS_HOT == urlBuilder.mode) {
                resources.getString(R.string.whats_hot)
            } else if (MODE_TOPLIST == urlBuilder.mode) {
                when (urlBuilder.keyword) {
                    "11" -> resources.getString(R.string.toplist_alltime)
                    "12" -> resources.getString(R.string.toplist_pastyear)
                    "13" -> resources.getString(R.string.toplist_pastmonth)
                    "15" -> resources.getString(R.string.toplist_yesterday)
                    else -> null
                }
            } else if (!TextUtils.isEmpty(keyword)) {
                keyword
            } else if (MathUtils.hammingWeight(category) == 1) {
                EhUtils.getCategory(category)
            } else {
                null
            }
        }

        fun startScene(scene: SceneFragment, lub: ListUrlBuilder?) {
            scene.startScene(getStartAnnouncer(lub))
        }

        fun getStartAnnouncer(lub: ListUrlBuilder?): Announcer {
            val args = Bundle()
            args.putString(KEY_ACTION, ACTION_LIST_URL_BUILDER)
            args.putParcelable(KEY_LIST_URL_BUILDER, lub)
            return Announcer(GalleryListScene::class.java).setArgs(args)
        }
    }
}
