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
import android.content.Context
import android.content.DialogInterface
import android.content.res.Resources
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.Toolbar
import androidx.core.util.size
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.CalendarConstraints.DateValidator
import com.google.android.material.datepicker.CompositeDateValidator
import com.google.android.material.datepicker.DateValidatorPointBackward
import com.google.android.material.datepicker.DateValidatorPointForward
import com.google.android.material.datepicker.MaterialDatePicker
import com.hippo.drawable.DrawerArrowDrawable
import com.hippo.easyrecyclerview.EasyRecyclerView
import com.hippo.easyrecyclerview.EasyRecyclerView.CustomChoiceListener
import com.hippo.easyrecyclerview.FastScroller.OnDragHandlerListener
import com.hippo.easyrecyclerview.LinearDividerItemDecoration
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.WindowInsetsAnimationHelper
import com.hippo.ehviewer.client.EhClient
import com.hippo.ehviewer.client.EhRequest
import com.hippo.ehviewer.client.data.FavListUrlBuilder
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.client.parser.FavoritesParser
import com.hippo.ehviewer.ui.CommonOperations
import com.hippo.ehviewer.ui.LocalActions
import com.hippo.ehviewer.widget.GalleryInfoContentHelper
import com.hippo.ehviewer.widget.SearchBar
import com.hippo.ehviewer.widget.BulkBar
import com.hippo.scene.Announcer
import com.hippo.util.getParcelableCompat
import com.hippo.util.toEpochMillis
import com.hippo.widget.ContentLayout
import com.hippo.ehviewer.widget.PageTools
import com.hippo.widget.SearchBarMover
import com.hippo.yorozuya.LayoutUtils
import com.hippo.yorozuya.ObjectUtils
import com.hippo.yorozuya.SimpleHandler
import androidx.lifecycle.lifecycleScope
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.FavoriteMigration
import com.hippo.ehviewer.dao.LocalFavoriteInfo
import com.hippo.util.withIOContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.hippo.yorozuya.ViewUtils
import kotlin.time.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.todayIn
import rikka.core.res.resolveColor

@SuppressLint("NotifyDataSetChanged", "RtlHardcoded")
class FavoritesScene :
    BaseScene(),
    OnDragHandlerListener,
    SearchBarMover.Helper,
    SearchBar.Helper,
    CustomChoiceListener {
    // For modify action
    private val mModifyGiList: MutableList<GalleryInfo> = ArrayList()
    var current = 0 // -1 for error
    var limit = 0 // -1 for error
    private var mRecyclerView: EasyRecyclerView? = null
    private var mSearchBar: SearchBar? = null
    private var mFabLayout: PageTools? = null
    private var mAdapter: FavoritesAdapter? = null
    private var mHelper: FavoritesHelper? = null
    private var mSearchBarMover: SearchBarMover? = null
    private var mLeftDrawable: DrawerArrowDrawable? = null
    private var mDrawerLayout: DrawerLayout? = null
    private var mDrawerAdapter: FavDrawerAdapter? = null
    private var mClient: EhClient? = null
    private var mFavCatArray: Array<String>? = Settings.favCat
    private var mFavCountArray: IntArray? = Settings.favCount
    private var mUrlBuilder: FavListUrlBuilder? = null
    private var bulkBar: BulkBar? = null
    private var mFavLocalCount = 0
    private var mFavCountSum = 0
    private var mHasFirstRefresh = false
    private var mSearchMode = false

    // Avoid unnecessary search bar update
    private var mOldFavCat: String? = null
    private var mOldKeyword: String? = null

    // For modify action
    private var migrating = false
    private var cloudJob: Job? = null

    override fun getNavCheckedItem(): Int = R.id.nav_favourite

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mClient = EhClient
        mFavLocalCount = Settings.favLocalCount
        mFavCountSum = Settings.favCloudCount
        if (savedInstanceState == null) {
            onInit()
        } else {
            onRestore(savedInstanceState)
        }
    }

    override fun onResume() {
        super.onResume()
        mAdapter?.type = Settings.listMode
        mAdapter?.refreshMarks()
    }

    private fun onInit() {
        mUrlBuilder = FavListUrlBuilder()
        mUrlBuilder!!.favCat = Settings.recentFavCat
        mSearchMode = false
    }

    private fun onRestore(savedInstanceState: Bundle) {
        mUrlBuilder = savedInstanceState.getParcelableCompat(KEY_URL_BUILDER)
        if (mUrlBuilder == null) {
            mUrlBuilder = FavListUrlBuilder()
        }
        mSearchMode = savedInstanceState.getBoolean(KEY_SEARCH_MODE)
        mHasFirstRefresh = savedInstanceState.getBoolean(KEY_HAS_FIRST_REFRESH)
        mFavCountArray = savedInstanceState.getIntArray(KEY_FAV_COUNT_ARRAY)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val hasFirstRefresh: Boolean = if (mHelper != null && 1 == mHelper!!.shownViewIndex) {
            false
        } else {
            mHasFirstRefresh
        }
        outState.putBoolean(KEY_HAS_FIRST_REFRESH, hasFirstRefresh)
        outState.putParcelable(KEY_URL_BUILDER, mUrlBuilder)
        outState.putBoolean(KEY_SEARCH_MODE, mSearchMode)
        outState.putIntArray(KEY_FAV_COUNT_ARRAY, mFavCountArray)
    }

    override fun onDestroy() {
        super.onDestroy()
        mClient = null
        mFavCatArray = null
        mFavCountArray = null
        mFavCountSum = 0
        mUrlBuilder = null
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val view = inflater.inflate(R.layout.scene_favorites, container, false)
        val context = requireContext()
        val mContentLayout = view.findViewById<ContentLayout>(R.id.content_layout)
        val activity = mainActivity!!
        mDrawerLayout = ViewUtils.`$$`(activity, R.id.draw_view) as DrawerLayout
        mRecyclerView = mContentLayout.recyclerView
        val fastScroller = mContentLayout.fastScroller
        mSearchBar = ViewUtils.`$$`(view, R.id.search_bar) as SearchBar
        mFabLayout = ViewUtils.`$$`(view, R.id.fab_layout) as PageTools
        ViewCompat.setWindowInsetsAnimationCallback(
            view,
            WindowInsetsAnimationHelper(
                WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_STOP,
                mFabLayout,
            ),
        )
        val paddingTopSB = resources.getDimensionPixelOffset(R.dimen.gallery_padding_top_search_bar)
        mHelper = FavoritesHelper()
        mHelper!!.setEmptyString(resources.getString(R.string.gallery_list_empty_hit))
        mContentLayout.setHelper(mHelper!!)
        mContentLayout.fastScroller.setOnDragHandlerListener(this)
        mContentLayout.setFitPaddingTop(paddingTopSB)
        mAdapter = FavoritesAdapter(inflater, resources, mRecyclerView!!, Settings.listMode)
        viewLifecycleOwner.lifecycle.addObserver(mAdapter!!.downloadBadges)
        viewLifecycleOwner.lifecycle.addObserver(mAdapter!!.readingBadges)
        mRecyclerView!!.clipToPadding = false
        mRecyclerView!!.clipChildren = false
        mRecyclerView!!.setChoiceMode(EasyRecyclerView.CHOICE_MODE_MULTIPLE_CUSTOM)
        mRecyclerView!!.setCustomCheckedListener(this)
        fastScroller.setPadding(
            fastScroller.paddingLeft,
            fastScroller.paddingTop + paddingTopSB,
            fastScroller.paddingRight,
            fastScroller.paddingBottom,
        )
        mLeftDrawable = DrawerArrowDrawable(context, theme.resolveColor(android.R.attr.colorControlNormal))
        mSearchBar!!.setLeftDrawable(mLeftDrawable!!)
        mSearchBar!!.findViewById<android.widget.TextView>(R.id.search_title)
            .setCompoundDrawablesRelative(null, null, null, null)
        mSearchBar!!.setHelper(this)
        updateSearchBar()
        updateJumpFab()
        mSearchBarMover = SearchBarMover(this, mSearchBar, mRecyclerView)
        mFabLayout!!.bind({ mRecyclerView?.isInCustomChoice == false }, ::runPageTool)
        bulkBar = view.findViewById<BulkBar>(R.id.bulk_bar).also {
            it.bind(mRecyclerView!!, downloads = false, ::runSelectionAction)
            addAboveSnackView(it)
        }
        addAboveSnackView(mFabLayout!!)

        // Restore search mode
        if (mSearchMode) {
            mSearchMode = false
            enterSearchMode(false)
        }

        // Only refresh for the first time
        if (!mHasFirstRefresh) {
            mHasFirstRefresh = true
            mHelper!!.firstRefresh()
        }
        return view
    }

    // keyword of mUrlBuilder, fav cat of mUrlBuilder, mFavCatArray.
    // They changed, call it
    private fun updateSearchBar() {
        val context = context
        if (null == context || null == mUrlBuilder || null == mSearchBar || null == mFavCatArray) {
            return
        }

        // Update title
        val favCatName: String = when (val favCat = mUrlBuilder!!.favCat) {
            in 0..9 -> {
                mFavCatArray!![favCat]
            }
            FavListUrlBuilder.FAV_CAT_LOCAL -> {
                getString(R.string.local_favorites)
            }
            else -> {
                getString(R.string.cloud_favorites)
            }
        }
        val keyword = mUrlBuilder!!.keyword
        if (TextUtils.isEmpty(keyword)) {
            if (favCatName != mOldFavCat || keyword != mOldKeyword) {
                mSearchBar!!.setTitle(getString(R.string.favorites_title, favCatName))
            }
        } else {
            if (!ObjectUtils.equal(favCatName, mOldFavCat) ||
                !ObjectUtils.equal(
                    keyword,
                    mOldKeyword,
                )
            ) {
                mSearchBar!!.setTitle(getString(R.string.favorites_title_2, favCatName, keyword))
            }
        }

        val local = mUrlBuilder!!.favCat == FavListUrlBuilder.FAV_CAT_LOCAL
        mSearchBar!!.apply {
            localFilter = local
            setAllowEmptySearch(local)
            setEditTextHint(if (local) getString(R.string.history_search_hint) else getString(R.string.favorites_search_bar_hint, favCatName))
        }
        updateSearchAction()
        mHelper?.setEmptyString(getString(if (local && !keyword.isNullOrEmpty()) {
            R.string.local_favorites_no_match
        } else {
            R.string.gallery_list_empty_hit
        }))
        mOldFavCat = favCatName
        mOldKeyword = keyword

        // Save recent fav cat
        Settings.putRecentFavCat(mUrlBuilder!!.favCat)
    }

    private fun updateSearchAction() {
        val bar = mSearchBar ?: return
        bar.findViewById<View>(R.id.search_menu).contentDescription =
            getString(if (mSearchMode) R.string.nav_back else R.string.open_navigation)
        val clear = bar.localFilter && !mSearchMode && !mUrlBuilder?.keyword.isNullOrEmpty()
        val icon = if (clear) R.drawable.v_close_dark_x24 else R.drawable.v_magnify_x24
        bar.setRightDrawable(AppCompatResources.getDrawable(bar.context, icon)!!)
        bar.findViewById<View>(R.id.search_action).contentDescription =
            getString(if (clear) R.string.history_clear_query else R.string.search)
    }

    private fun updateJumpFab() {
        mFabLayout?.favorites(mUrlBuilder?.favCat == FavListUrlBuilder.FAV_CAT_LOCAL)
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        // Favorites are paged and have no stable adapter IDs. Never reuse checked
        // positions against a newly fetched list.
        if (savedInstanceState != null) mRecyclerView?.outOfCustomChoiceMode()
    }

    override fun onStop() {
        mFabLayout?.close()
        cloudJob?.cancel()
        super.onStop()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        if (mHelper?.shownViewIndex == 1) mHasFirstRefresh = false
        if (null != mRecyclerView) {
            mRecyclerView!!.stopScroll()
            mRecyclerView = null
        }
        if (null != mFabLayout) {
            removeAboveSnackView(mFabLayout!!)
            bulkBar?.let { removeAboveSnackView(it) }
            bulkBar = null
            mFabLayout = null
        }
        mAdapter = null
        mSearchBar = null
        mSearchBarMover = null
        mLeftDrawable = null
        mOldFavCat = null
        mOldKeyword = null
    }

    override fun onCreateDrawerView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.drawer_list_rv, container, false)
        val context = requireContext()
        val toolbar = ViewUtils.`$$`(view, R.id.toolbar) as Toolbar
        toolbar.setTitle(R.string.collections)
        toolbar.inflateMenu(R.menu.drawer_favorites)
        toolbar.setOnMenuItemClickListener { item: MenuItem ->
            val id = item.itemId
            if (id == R.id.action_default_favorites_slot) {
                val items = arrayOfNulls<String>(12)
                items[0] = getString(R.string.let_me_select)
                items[1] = getString(R.string.local_favorites)
                val favCat = Settings.favCat
                System.arraycopy(favCat, 0, items, 2, 10)
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.default_favorites_collection)
                    .setItems(items) { _: DialogInterface?, which: Int ->
                        Settings.putDefaultFavSlot(
                            which - 2,
                        )
                        if (which == 0) {
                            Settings.putNeverAddFavNotes(false)
                        }
                    }
                    .show()
                return@setOnMenuItemClickListener true
            }
            false
        }
        val recyclerView = view.findViewById<EasyRecyclerView>(R.id.recycler_view_drawer)
        recyclerView.layoutManager = LinearLayoutManager(context)
        val decoration = LinearDividerItemDecoration(
            LinearDividerItemDecoration.VERTICAL,
            theme.resolveColor(R.attr.dividerColor),
            LayoutUtils.dp2pix(context, 1f),
        )
        decoration.setShowLastDivider(true)
        recyclerView.addItemDecoration(decoration)
        mDrawerAdapter = FavDrawerAdapter(inflater)
        recyclerView.adapter = mDrawerAdapter
        return view
    }

    override fun onDestroyDrawerView() {
        super.onDestroyDrawerView()
        mDrawerAdapter = null
    }

    override fun onBackPressed() {
        if (mRecyclerView != null && mRecyclerView!!.isInCustomChoice) {
            mRecyclerView!!.outOfCustomChoiceMode()
        } else if (mFabLayout != null && mFabLayout!!.isExpanded) {
            mFabLayout!!.close()
        } else if (mSearchMode) {
            exitSearchMode()
        } else {
            finish()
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
        mSearchBarMover?.returnSearchBarPosition()
    }

    fun onItemClick(view: View, position: Int): Boolean {
        if (mDrawerLayout != null && mDrawerLayout!!.isDrawerOpen(GravityCompat.END)) {
            // Skip if in search mode
            if (mRecyclerView != null && mRecyclerView!!.isInCustomChoice) {
                return false
            }
            if (mUrlBuilder == null || mHelper == null) {
                return false
            }

            // Local favorite position is 0, All favorite position is 1, so position - 2 is OK
            val newFavCat = position - 2

            // Check is the same
            if (mUrlBuilder!!.favCat == newFavCat) {
                return true
            }
            exitSearchMode()
            mUrlBuilder!!.keyword = null
            mSearchBar?.setText("")
            mUrlBuilder!!.favCat = newFavCat
            updateSearchBar()
            updateJumpFab()
            mHelper!!.refresh()
            closeDrawer(GravityCompat.END)
        } else {
            if (mRecyclerView != null && mRecyclerView!!.isInCustomChoice) {
                mRecyclerView!!.toggleItemChecked(position)
            } else if (mHelper != null) {
                val gi = mHelper!!.getDataAtEx(position) ?: return false
                val args = Bundle()
                args.putString(
                    GalleryDetailScene.KEY_ACTION,
                    GalleryDetailScene.ACTION_GALLERY_INFO,
                )
                args.putParcelable(GalleryDetailScene.KEY_GALLERY_INFO, gi)
                val announcer = Announcer(GalleryDetailScene::class.java).setArgs(args)
                view.findViewById<View>(R.id.thumb)?.let {
                    announcer.setTranHelper(EnterGalleryDetailTransaction(it))
                }
                startScene(announcer)
            }
        }
        return true
    }

    fun onItemLongClick(position: Int): Boolean {
        if (cloudJob?.isActive == true) return true
        // Can not into
        if (mRecyclerView != null && !mSearchMode) {
            if (!mRecyclerView!!.isInCustomChoice) {
                mRecyclerView!!.intoCustomChoiceMode()
            }
            mRecyclerView!!.toggleItemChecked(position)
        }
        return true
    }

    // SearchBarMover.Helper
    override fun isValidView(recyclerView: RecyclerView): Boolean = recyclerView == mRecyclerView

    // SearchBarMover.Helper
    override fun getValidRecyclerView(): RecyclerView? = mRecyclerView

    // SearchBarMover.Helper
    override fun forceShowSearchBar(): Boolean = false

    // SearchBar.Helper
    override fun onClickTitle() {
        // Skip if in search mode
        if (mRecyclerView != null && mRecyclerView!!.isInCustomChoice) {
            return
        }
        if (!mSearchMode) {
            enterSearchMode(true)
        }
    }

    // SearchBar.Helper
    override fun onClickLeftIcon() {
        // Skip if in search mode
        if (mRecyclerView != null && mRecyclerView!!.isInCustomChoice) {
            return
        }
        if (mSearchMode) {
            exitSearchMode()
        } else {
            toggleDrawer(GravityCompat.START)
        }
    }

    // SearchBar.Helper
    override fun onClickRightIcon() {
        // Skip if in search mode
        if (mRecyclerView != null && mRecyclerView!!.isInCustomChoice) {
            return
        }
        if (!mSearchMode && mSearchBar?.localFilter == true && !mUrlBuilder?.keyword.isNullOrEmpty()) {
            mSearchBar?.setText("")
            onApplySearch("")
        } else if (!mSearchMode) {
            enterSearchMode(true)
        } else if (mSearchBar != null) {
            if (!mSearchBar!!.localFilter && mSearchBar!!.getEditText().length() == 0) {
                exitSearchMode()
            } else {
                mSearchBar!!.applySearch()
            }
        }
    }

    // SearchBar.Helper
    override fun onSearchEditTextClick() {}

    // SearchBar.Helper
    override fun onApplySearch(query: String) {
        // Skip if in search mode
        if (mRecyclerView != null && mRecyclerView!!.isInCustomChoice) {
            return
        }
        if (mUrlBuilder == null || mHelper == null) {
            return
        }
        exitSearchMode()
        mUrlBuilder!!.keyword = query.ifEmpty { null }
        updateSearchBar()
        mHelper!!.refresh()
    }

    // SearchBar.Helper
    override fun onSearchEditTextBackPressed() {
        onBackPressed()
    }

    // SearchBar.Helper
    override fun onReceiveContent(uri: Uri?) {}

    private fun showGoToDialog() {
        val context = context
        if (null == context || null == mHelper) {
            return
        }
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

    private fun runPageTool(id: Int) {
        val helper = mHelper ?: return
        when (id) {
            R.id.tool_drawer -> openDrawer(GravityCompat.END)
            R.id.tool_date -> showGoToDialog()
            R.id.tool_last -> helper.goTo("1-0", false)
            R.id.tool_refresh -> helper.refresh()
        }
    }

    private fun runSelectionAction(id: Int) {
        val context = context ?: return
        if (mRecyclerView?.isInCustomChoice != true || mHelper == null) return
        mModifyGiList.clear()
        mRecyclerView!!.checkedItemPositions?.let {
            for (i in 0 until it.size) {
                if (it.valueAt(i)) {
                    mHelper!!.getDataAtEx(it.keyAt(i))?.let { gi ->
                        mModifyGiList.add(gi)
                    }
                }
            }
        }
        if (mModifyGiList.isEmpty() || mModifyGiList.size != mRecyclerView!!.checkedItemCount) {
            mModifyGiList.clear()
            return
        }
        when (id) {
            R.id.bulk_download -> {
                val activity: Activity? = mainActivity
                if (activity != null) {
                    // CommonOperations Actions
                    CommonOperations.startDownload(mainActivity!!, mModifyGiList, false)
                }
                mModifyGiList.clear()
                if (mRecyclerView != null && mRecyclerView!!.isInCustomChoice) {
                    mRecyclerView!!.outOfCustomChoiceMode()
                }
            }
            R.id.bulk_remove -> {
                val helper = DeleteDialogHelper()
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.delete_favorites_dialog_title)
                    .setMessage(
                        getString(
                            R.string.delete_favorites_dialog_message,
                            mModifyGiList.size,
                        ),
                    )
                    .setPositiveButton(android.R.string.ok, helper)
                    .setOnCancelListener(helper)
                    .show()
            }
            R.id.bulk_move -> {
                val helper = MoveDialogHelper()
                // First is local favorite, the other 10 is cloud favorite
                val array = arrayOfNulls<String>(11)
                array[0] = getString(R.string.local_favorites)
                System.arraycopy(Settings.favCat, 0, array, 1, 10)
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.move_favorites_dialog_title)
                    .setItems(array, helper)
                    .setOnCancelListener(helper)
                    .show()
            }
        }
    }

    override fun onIntoCustomChoice(view: EasyRecyclerView) {
        mFabLayout?.close()
        mFabLayout?.visibility = View.GONE
        bulkBar?.show(view.checkedItemCount)
        mHelper?.setRefreshLayoutEnable(false)
        // Lock drawer
        setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START)
        setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.END)
    }

    override fun onOutOfCustomChoice(view: EasyRecyclerView) {
        bulkBar?.hide()
        mFabLayout?.visibility = View.VISIBLE
        mHelper?.setRefreshLayoutEnable(true)
        // Unlock drawer
        setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.START)
        setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.END)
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

    private fun enterSearchMode(animation: Boolean) {
        if (mSearchMode || mSearchBar == null || mSearchBarMover == null || mLeftDrawable == null) {
            return
        }
        mSearchMode = true
        if (mSearchBar!!.localFilter) {
            mSearchBar!!.setText(mUrlBuilder?.keyword.orEmpty())
            mSearchBar!!.cursorToEnd()
        }
        updateSearchAction()
        mSearchBar!!.setState(SearchBar.STATE_SEARCH_LIST, animation)
        mSearchBarMover!!.returnSearchBarPosition(animation)
        mLeftDrawable!!.setArrow(ANIMATE_TIME)
    }

    private fun exitSearchMode() {
        if (!mSearchMode || mSearchBar == null || mSearchBarMover == null || mLeftDrawable == null) {
            return
        }
        mSearchMode = false
        mSearchBar!!.setState(SearchBar.STATE_NORMAL, true)
        updateSearchAction()
        mSearchBarMover!!.returnSearchBarPosition()
        mLeftDrawable!!.setMenu(ANIMATE_TIME)
    }

    private fun onGetFavoritesSuccess(result: FavoritesParser.Result, taskId: Int) {
        if (mHelper != null && mHelper!!.isCurrentTask(taskId)) {
            if (mFavCatArray != null) {
                System.arraycopy(result.catArray, 0, mFavCatArray!!, 0, 10)
            }
            mFavCountArray = result.countArray
            mFavCountSum = 0
            for (i in 0..9) {
                mFavCountSum += mFavCountArray!![i]
            }
            Settings.putFavCloudCount(mFavCountSum)
            updateSearchBar()
            mHelper!!.onGetPageData(taskId, 0, 0, result.prev, result.next, result.galleryInfoList)
            mDrawerAdapter?.notifyDataSetChanged()
        }
    }

    private fun onGetFavoritesFailure(e: Exception, taskId: Int) {
        if (mHelper != null && mHelper!!.isCurrentTask(taskId)) {
            mHelper!!.onGetException(taskId, e)
        }
    }

    private fun onGetFavoritesLocal(keyword: String?, taskId: Int) {
        val helper = mHelper ?: return
        if (view == null || !helper.isCurrentTask(taskId)) return
        // A newly opened list must observe earlier confirmed local writes even after recreation.
        LocalActions.submit({
            if (keyword.isNullOrEmpty()) EhDB.allLocalFavorites else EhDB.searchLocalFavorites(keyword)
        }) { result ->
            if (view == null || mHelper !== helper || !helper.isCurrentTask(taskId)) return@submit
            val list = result.getOrElse {
                onGetFavoritesFailure(it as? Exception ?: Exception(it), taskId)
                return@submit
            }
            if (list.isEmpty()) {
                mHelper!!.onGetPageData(taskId, 0, 0, null, null, list)
            } else {
                mHelper!!.onGetPageData(taskId, 1, 0, null, null, list)
            }
            if (TextUtils.isEmpty(keyword)) {
                mFavLocalCount = list.size
                Settings.putFavLocalCount(mFavLocalCount)
                mDrawerAdapter?.notifyDataSetChanged()
            }
        }
    }

    private class FavDrawerHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val key: TextView = ViewUtils.`$$`(itemView, R.id.key) as TextView
        val value: TextView = ViewUtils.`$$`(itemView, R.id.value) as TextView
    }

    private fun migrateLocal(slot: Int) {
        if (migrating || slot !in 0..9) return
        val snapshot = mModifyGiList.filterIsInstance<LocalFavoriteInfo>()
        if (snapshot.size != mModifyGiList.size || snapshot.isEmpty()) {
            showTip(R.string.add_to_favorite_failure, LENGTH_LONG)
            return
        }
        mModifyGiList.clear()
        migrating = true
        val name = mFavCatArray?.getOrNull(slot)
        lifecycleScope.launch {
            try {
                val remaining = withIOContext {
                    FavoriteMigration.move(snapshot, slot, EhApplication.ehDatabase.localFavoritesDao(),
                        EhEngine::moveFavorite) { gid, target ->
                        EhDB.updateHistoryFavSlot(gid, target)
                        SimpleHandler.getInstance().post {
                            EhApplication.favouriteStatusRouter.modifyFavourites(gid, target, name)
                        }
                    }
                }
                if (remaining > 0 && isAdded) showTip(R.string.favorite_move_incomplete, LENGTH_LONG)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isAdded) showTip(R.string.favorite_move_incomplete, LENGTH_LONG)
            } finally {
                migrating = false
                if (view != null && mUrlBuilder?.favCat == FavListUrlBuilder.FAV_CAT_LOCAL) mHelper?.refresh()
            }
        }
    }

    private inner class GetFavoritesListener(
        context: Context,
        private val mTaskId: Int,
    ) : EhCallback<FavoritesScene?, FavoritesParser.Result>(context) {
        override fun onSuccess(result: FavoritesParser.Result) {
            Settings.favCat = result.catArray
            Settings.favCount = result.countArray
            onGetFavoritesSuccess(result, mTaskId)
        }

        override fun onFailure(e: Exception) = onGetFavoritesFailure(e, mTaskId)

        override fun onCancel() {}
    }

    private inner class FavDrawerAdapter(private val mInflater: LayoutInflater) : RecyclerView.Adapter<FavDrawerHolder>() {
        override fun getItemViewType(position: Int): Int = position

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FavDrawerHolder = FavDrawerHolder(mInflater.inflate(R.layout.item_drawer_favorites, parent, false))

        @SuppressLint("SetTextI18n")
        override fun onBindViewHolder(holder: FavDrawerHolder, position: Int) {
            when (position) {
                0 -> {
                    holder.key.setText(R.string.local_favorites)
                    holder.value.text = mFavLocalCount.toString()
                    holder.itemView.isEnabled = true
                }
                1 -> {
                    holder.key.setText(R.string.cloud_favorites)
                    holder.value.text = mFavCountSum.toString()
                    holder.itemView.isEnabled = true
                }
                else -> {
                    if (null == mFavCatArray || null == mFavCountArray || mFavCatArray!!.size < position - 1 || mFavCountArray!!.size < position - 1) {
                        return
                    }
                    holder.key.text = mFavCatArray!![position - 2]
                    holder.value.text = mFavCountArray!![position - 2].toString()
                    holder.itemView.isEnabled = true
                }
            }
            holder.itemView.setOnClickListener { onItemClick(holder.itemView, position) }
        }

        override fun getItemCount(): Int = if (null == mFavCatArray) {
            2
        } else {
            12
        }
    }

    private fun deleteLocalSelection() {
        val rows = mModifyGiList.map { LocalFavoriteInfo(it) }
        mModifyGiList.clear()
        LocalActions.submit({ EhDB.editLocalFavorites(rows, false) }) { result ->
            if (result.isFailure) {
                if (isAdded) showTip(R.string.remove_from_favorite_failure, LENGTH_LONG)
                return@submit
            }
            for (row in rows) {
                EhApplication.favouriteStatusRouter.publish(row.gid) { it.updateLocalFavorite(false) }
            }
            if (view != null && mUrlBuilder?.favCat == FavListUrlBuilder.FAV_CAT_LOCAL) mHelper?.refresh()
        }
    }

    private fun changeCloudSelection(target: Int, copyLocal: Boolean = false) {
        val helper = mHelper ?: return
        val url = mUrlBuilder?.build() ?: return
        val rows = mModifyGiList.distinctBy { it.gid }
        mModifyGiList.clear()
        if (rows.isEmpty() || cloudJob?.isActive == true) return
        val selection = rows.map { EhEngine.CloudFavorite(it.gid, it.token, it.favoriteSlot) }
        val copies = if (copyLocal) rows.map { LocalFavoriteInfo(it).apply { time = System.currentTimeMillis() } } else emptyList()
        cloudJob = viewLifecycleOwner.lifecycleScope.launch {
            var copied = false
            try {
                if (copyLocal) {
                    val count = withIOContext {
                        EhDB.putLocalFavorites(copies)
                        EhApplication.ehDatabase.localFavoritesDao().count()
                    }
                    copied = true
                    mFavLocalCount = count
                    Settings.putFavLocalCount(count)
                    mDrawerAdapter?.notifyDataSetChanged()
                }
                val changes = withIOContext {
                    EhEngine.modifyFavorites(url, selection, target) { !copyLocal || EhDB.containLocalFavorites(it) }
                }
                val slots = withIOContext { EhDB.applyCloudFavorites(changes.confirmed, target) }
                for (item in selection) {
                    val slot = slots[item.gid] ?: continue
                    EhApplication.favouriteStatusRouter.modifyFavourites(item.gid, slot, mFavCatArray?.getOrNull(slot))
                    if (item.source != slot) {
                        mFavCountArray?.let { counts ->
                            if (item.source in counts.indices) counts[item.source] = (counts[item.source] - 1).coerceAtLeast(0)
                            if (slot in counts.indices) counts[slot]++
                        }
                    }
                }
                if (slots.isNotEmpty()) {
                    mFavCountArray?.let {
                        Settings.favCount = it
                        mFavCountSum = it.sum()
                        Settings.putFavCloudCount(mFavCountSum)
                    }
                    mDrawerAdapter?.notifyDataSetChanged()
                    helper.applyChanges(slots)
                }
                val failed = changes.failed.size
                val unknown = selection.size - slots.size - failed
                val message = if (unknown + failed == 0) getString(R.string.cloud_batch_done, slots.size)
                    else getString(R.string.cloud_batch_incomplete, slots.size, failed, unknown)
                showTip(if (copied) getString(R.string.cloud_batch_copied, message) else message, LENGTH_LONG)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                showTip(if (copyLocal && !copied) R.string.add_to_favorite_failure else R.string.cloud_batch_sync_error, LENGTH_LONG)
            }
        }
    }

    private inner class DeleteDialogHelper :
        DialogInterface.OnClickListener,
        DialogInterface.OnCancelListener {
        override fun onClick(dialog: DialogInterface, which: Int) {
            if (which != DialogInterface.BUTTON_POSITIVE) {
                return
            }
            if (mRecyclerView == null || mHelper == null || mUrlBuilder == null) {
                return
            }
            mRecyclerView!!.outOfCustomChoiceMode()
            if (mUrlBuilder!!.favCat == FavListUrlBuilder.FAV_CAT_LOCAL) { // Delete local fav
                deleteLocalSelection()
            } else { // Delete cloud fav
                changeCloudSelection(-1)
            }
        }

        override fun onCancel(dialog: DialogInterface) {
            mModifyGiList.clear()
        }
    }

    private inner class MoveDialogHelper :
        DialogInterface.OnClickListener,
        DialogInterface.OnCancelListener {
        override fun onClick(dialog: DialogInterface, which: Int) {
            if (mRecyclerView == null || mHelper == null || mUrlBuilder == null) {
                return
            }
            val srcCat = mUrlBuilder!!.favCat
            val dstCat: Int = if (which == 0) {
                FavListUrlBuilder.FAV_CAT_LOCAL
            } else {
                which - 1
            }
            if (srcCat == dstCat) {
                return
            }
            mRecyclerView!!.outOfCustomChoiceMode()
            if (srcCat == FavListUrlBuilder.FAV_CAT_LOCAL) { // Move from local to cloud
                migrateLocal(dstCat)
            } else if (dstCat == FavListUrlBuilder.FAV_CAT_LOCAL) { // Move from cloud to local
                changeCloudSelection(-1, copyLocal = true)
            } else {
                changeCloudSelection(dstCat)
            }
        }

        override fun onCancel(dialog: DialogInterface) {
            mModifyGiList.clear()
        }
    }

    private inner class FavoritesAdapter(
        inflater: LayoutInflater,
        resources: Resources,
        recyclerView: RecyclerView,
        type: Int,
    ) : GalleryAdapter(inflater, resources, recyclerView, type, false) {
        override fun getItemCount(): Int = if (null != mHelper) mHelper!!.size() else 0

        override fun onItemClick(view: View, position: Int) {
            this@FavoritesScene.onItemClick(view, position)
        }

        override fun onItemLongClick(view: View, position: Int): Boolean = this@FavoritesScene.onItemLongClick(position)

        override fun getDataAt(position: Int): GalleryInfo? = if (null != mHelper) mHelper!!.getDataAtEx(position) else null
    }

    private inner class FavoritesHelper : GalleryInfoContentHelper() {
        fun applyChanges(slots: Map<Long, Int>) {
            val category = mUrlBuilder?.favCat ?: return
            removeRows { row ->
                val slot = slots[row?.gid] ?: return@removeRows false
                row?.updateFavorite(slot, mFavCatArray?.getOrNull(slot))
                slot < 0 || category >= 0 && category != slot
            }
        }

        override fun getPageData(
            taskId: Int,
            type: Int,
            page: Int,
            index: String?,
            isNext: Boolean,
        ) {
            val activity = mainActivity
            if (null == activity || null == mUrlBuilder || null == mClient) {
                return
            }
            cloudJob?.cancel()
            if (mUrlBuilder!!.favCat == FavListUrlBuilder.FAV_CAT_LOCAL) {
                val keyword = mUrlBuilder!!.keyword
                SimpleHandler.getInstance().post { onGetFavoritesLocal(keyword, taskId) }
            } else {
                mUrlBuilder!!.setIndex(index, isNext)
                mUrlBuilder!!.jumpTo = jumpTo
                val url = mUrlBuilder!!.build()
                val request = EhRequest()
                request.setMethod(EhClient.METHOD_GET_FAVORITES)
                request.setCallback(GetFavoritesListener(context, taskId))
                request.setArgs(url)
                request.enqueue(this@FavoritesScene)
            }
        }

        override val context
            get() = this@FavoritesScene.requireContext()

        override fun notifyDataSetChanged() {
            // Ensure outOfCustomChoiceMode to avoid error
            mRecyclerView?.outOfCustomChoiceMode()
            mAdapter?.notifyDataSetChanged()
        }

        override fun notifyItemRangeInserted(positionStart: Int, itemCount: Int) {
            mAdapter?.notifyItemRangeInserted(positionStart, itemCount)
        }

        override fun onShowView(hiddenView: View, shownView: View) {
            mSearchBarMover?.showSearchBar()
        }

        override fun isDuplicate(d1: GalleryInfo?, d2: GalleryInfo?): Boolean = d1?.gid == d2?.gid && d1 != null && d2 != null

        override fun onScrollToPosition(position: Int) {
            if (0 == position) {
                mSearchBarMover?.showSearchBar()
            }
        }
    }

    companion object {
        private const val ANIMATE_TIME = 300L
        private const val KEY_URL_BUILDER = "url_builder"
        private const val KEY_SEARCH_MODE = "search_mode"
        private const val KEY_HAS_FIRST_REFRESH = "has_first_refresh"
        private const val KEY_FAV_COUNT_ARRAY = "fav_count_array"
    }
}
