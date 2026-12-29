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
package com.hippo.ehviewer.widget

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.util.AttributeSet
import android.util.Log
import android.util.SparseArray
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.IntDef
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayout.OnTabSelectedListener
import com.hippo.easyrecyclerview.EasyRecyclerView
import com.hippo.easyrecyclerview.MarginItemDecoration
import com.hippo.easyrecyclerview.SimpleHolder
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.exception.EhException
import com.hippo.util.getParcelableCompat
import com.hippo.widget.RadioGridGroup
import com.hippo.yorozuya.ViewUtils

@SuppressLint("InflateParams")
class SearchLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : EasyRecyclerView(
    context,
    attrs,
    defStyle,
),
    CompoundButton.OnCheckedChangeListener,
    View.OnClickListener,
    ImageSearchLayout.Helper,
    OnTabSelectedListener {
    private var mInflater: LayoutInflater? = null

    @SearchMode
    private var mSearchMode = SEARCH_MODE_NORMAL
    private var mEnableAdvance = false
    private var mNormalView: View? = null
    private var mCategoryTable: CategoryTable? = null
    private var mNormalSearchMode: RadioGridGroup? = null
    private var mNormalSearchModeHelp: ImageView? = null
    private var mEnableAdvanceSwitch: MaterialSwitch? = null
    private var mAdvanceView: View? = null
    private var mTableAdvanceSearch: AdvanceSearchTable? = null
    private var mImageView: ImageSearchLayout? = null
    private var mActionView: View? = null
    private var mAction: TabLayout? = null
    private var mLayoutManager: LinearLayoutManager? = null
    private var mAdapter: SearchAdapter? = null
    private var mHelper: Helper? = null

    init {
        val resources = context.resources
        mInflater = LayoutInflater.from(context)
        mLayoutManager = SearchLayoutManager(context)
        mAdapter = SearchAdapter()
        mAdapter!!.setHasStableIds(true)
        setLayoutManager(mLayoutManager)
        setAdapter(mAdapter)
        setHasFixedSize(true)
        setClipToPadding(false)
        (itemAnimator as DefaultItemAnimator?)!!.supportsChangeAnimations = false
        val margin = resources.getDimensionPixelSize(R.dimen.search_form_margin)
        val side = maxOf(margin, resources.getDimensionPixelSize(R.dimen.search_layout_margin_h))
        val decoration = MarginItemDecoration(margin, side, margin, side, margin)
        addItemDecoration(decoration)
        decoration.applyPaddings(this)

        // Create normal view
        val normalView = mInflater!!.inflate(R.layout.search_normal, null)
        mNormalView = normalView
        mCategoryTable = normalView.findViewById(R.id.search_category_table)
        mNormalSearchMode = normalView.findViewById(R.id.normal_search_mode)
        mNormalSearchModeHelp = normalView.findViewById(R.id.normal_search_mode_help)
        mEnableAdvanceSwitch = normalView.findViewById(R.id.search_enable_advance)
        mNormalSearchModeHelp!!.setOnClickListener(this)
        mEnableAdvanceSwitch!!.setOnCheckedChangeListener(this)
        if (resources.configuration.fontScale >= 1.3f) mNormalSearchMode!!.setColumnCount(1)

        // Create advance view
        mAdvanceView = mInflater!!.inflate(R.layout.search_advance, null)
        mTableAdvanceSearch = mAdvanceView!!.findViewById(R.id.search_advance_search_table)

        // Create image view
        mImageView = mInflater!!.inflate(R.layout.search_image, null) as ImageSearchLayout
        mImageView!!.setHelper(this)

        // Create action view
        mActionView = mInflater!!.inflate(R.layout.search_action, null)
        mActionView!!.setLayoutParams(
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT,
            ),
        )
        mAction = mActionView!!.findViewById(R.id.action)
        mAction!!.addOnTabSelectedListener(this)
    }

    fun setHelper(helper: Helper?) {
        mHelper = helper
    }

    fun scrollSearchContainerToTop() {
        mLayoutManager!!.scrollToPositionWithOffset(0, 0)
    }

    fun editFilters(source: ListUrlBuilder) {
        setSearchMode(SEARCH_MODE_NORMAL)
        setNormalSearchMode(if (source.mode == ListUrlBuilder.MODE_SUBSCRIPTION) R.id.search_subscription_search else R.id.search_normal_search)
        mCategoryTable!!.category = source.category
        mTableAdvanceSearch!!.apply {
            advanceSearch = source.advanceSearch.coerceAtLeast(0)
            minRating = source.minRating
            pageFrom = source.pageFrom
            pageTo = source.pageTo
        }
        mEnableAdvanceSwitch!!.isChecked = source.advanceSearch >= 0
    }

    fun setImageUri(imageUri: Uri?) {
        mImageView!!.setImageUri(imageUri)
    }

    fun setNormalSearchMode(id: Int) {
        mNormalSearchMode!!.check(id)
    }

    override fun onSelectImage() {
        if (mHelper != null) {
            mHelper!!.onSelectImage()
        }
    }

    override fun dispatchSaveInstanceState(container: SparseArray<Parcelable>) {
        super.dispatchSaveInstanceState(container)
        mNormalView!!.saveHierarchyState(container)
        mAdvanceView!!.saveHierarchyState(container)
        mImageView!!.saveHierarchyState(container)
        mActionView!!.saveHierarchyState(container)
    }

    override fun dispatchRestoreInstanceState(container: SparseArray<Parcelable>) {
        super.dispatchRestoreInstanceState(container)
        mNormalView!!.restoreHierarchyState(container)
        mAdvanceView!!.restoreHierarchyState(container)
        mImageView!!.restoreHierarchyState(container)
        mActionView!!.restoreHierarchyState(container)
    }

    override fun onSaveInstanceState(): Parcelable {
        val state = Bundle()
        state.putParcelable(STATE_KEY_SUPER, super.onSaveInstanceState())
        state.putInt(STATE_KEY_SEARCH_MODE, mSearchMode)
        state.putBoolean(STATE_KEY_ENABLE_ADVANCE, mEnableAdvanceSwitch!!.isChecked)
        return state
    }

    override fun onRestoreInstanceState(state: Parcelable) {
        if (state is Bundle) {
            super.onRestoreInstanceState(state.getParcelableCompat(STATE_KEY_SUPER)!!)
            mSearchMode = state.getInt(STATE_KEY_SEARCH_MODE)
            mEnableAdvance = state.getBoolean(STATE_KEY_ENABLE_ADVANCE)
        }
    }

    override fun onCheckedChanged(buttonView: CompoundButton, isChecked: Boolean) {
        if (buttonView !== mEnableAdvanceSwitch || mEnableAdvance == isChecked) return
        mEnableAdvance = isChecked
        if (mSearchMode == SEARCH_MODE_NORMAL) {
            if (isChecked) {
                mAdapter!!.notifyItemInserted(ADVANCED_POSITION)
            } else {
                mAdapter!!.notifyItemRemoved(ADVANCED_POSITION)
            }
            mHelper?.onChangeSearchMode()
        }
    }

    fun formatListUrlBuilder(urlBuilder: ListUrlBuilder, query: String?) {
        urlBuilder.reset()
        when (mSearchMode) {
            SEARCH_MODE_NORMAL -> {
                val nsMode = mNormalSearchMode!!.checkedRadioButtonId
                when (nsMode) {
                    R.id.search_subscription_search -> {
                        urlBuilder.mode = ListUrlBuilder.MODE_SUBSCRIPTION
                    }
                    R.id.search_specify_uploader -> {
                        urlBuilder.mode = ListUrlBuilder.MODE_UPLOADER
                    }
                    R.id.search_specify_tag -> {
                        urlBuilder.mode = ListUrlBuilder.MODE_TAG
                    }
                    else -> {
                        urlBuilder.mode = ListUrlBuilder.MODE_NORMAL
                    }
                }
                urlBuilder.keyword = query
                urlBuilder.category = mCategoryTable!!.category
                if (mEnableAdvanceSwitch!!.isChecked) {
                    val table = mTableAdvanceSearch!!
                    try {
                        table.validatePages()
                    } catch (e: EhException) {
                        // The user may have scrolled the entire advanced card out of the RecyclerView.
                        if (!table.isAttachedToWindow) mLayoutManager!!.scrollToPositionWithOffset(ADVANCED_POSITION, 0)
                        throw e
                    }
                    urlBuilder.advanceSearch = table.advanceSearch
                    urlBuilder.minRating = table.minRating
                    urlBuilder.pageFrom = table.pageFrom
                    urlBuilder.pageTo = table.pageTo
                }
            }
            SEARCH_MODE_IMAGE -> {
                urlBuilder.mode = ListUrlBuilder.MODE_IMAGE_SEARCH
                mImageView!!.formatListUrlBuilder(urlBuilder)
            }
        }
    }

    override fun onClick(v: View) {
        if (mNormalSearchModeHelp === v) {
            MaterialAlertDialogBuilder(context)
                .setMessage(R.string.search_tip)
                .show()
        }
    }

    override fun onTabSelected(tab: TabLayout.Tab) {
        post { if (tab.isSelected) setSearchMode(tab.position) }
    }

    fun setSearchMode(@SearchMode mode: Int) {
        if (mAction!!.selectedTabPosition != mode) mAction!!.getTabAt(mode)?.select()
        if (mSearchMode == mode) return
        val oldItemCount = mAdapter!!.getItemCount()
        mSearchMode = mode
        val newItemCount = mAdapter!!.getItemCount()
        mAdapter!!.notifyItemRangeRemoved(1, oldItemCount - 1)
        mAdapter!!.notifyItemRangeInserted(1, newItemCount - 1)
        if (mHelper != null) {
            mHelper!!.onChangeSearchMode()
        }
    }

    override fun onTabUnselected(tab: TabLayout.Tab) {}
    override fun onTabReselected(tab: TabLayout.Tab) {}

    @IntDef(SEARCH_MODE_NORMAL, SEARCH_MODE_IMAGE)
    @Retention(AnnotationRetention.SOURCE)
    private annotation class SearchMode
    interface Helper {
        fun onChangeSearchMode()
        fun onSelectImage()
    }

    internal class SearchLayoutManager(context: Context?) : LinearLayoutManager(context) {
        override fun onLayoutChildren(recycler: Recycler, state: State) {
            try {
                super.onLayoutChildren(recycler, state)
            } catch (e: IndexOutOfBoundsException) {
                Log.e("SearchLayout", "Error", e)
            }
        }
    }

    private inner class SearchAdapter : Adapter<SimpleHolder>() {
        override fun getItemCount(): Int = if (mSearchMode == SEARCH_MODE_NORMAL && mEnableAdvance) 3 else 2

        override fun getItemViewType(position: Int): Int = when (position) {
            0 -> ITEM_TYPE_ACTION
            ADVANCED_POSITION -> ITEM_TYPE_NORMAL_ADVANCE
            else -> if (mSearchMode == SEARCH_MODE_NORMAL) ITEM_TYPE_NORMAL else ITEM_TYPE_IMAGE
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SimpleHolder {
            val view: View?
            if (viewType == ITEM_TYPE_ACTION) {
                ViewUtils.removeFromParent(mActionView)
                view = mActionView
            } else {
                view = mInflater!!.inflate(R.layout.search_category, parent, false)
                val title = view.findViewById<TextView>(R.id.category_title)
                val content = view.findViewById<FrameLayout>(R.id.category_content)
                when (viewType) {
                    ITEM_TYPE_NORMAL -> {
                        title.setText(R.string.key_category)
                        ViewUtils.removeFromParent(mNormalView)
                        content.addView(mNormalView)
                    }
                    ITEM_TYPE_NORMAL_ADVANCE -> {
                        title.setText(R.string.search_advance)
                        ViewUtils.removeFromParent(mAdvanceView)
                        content.addView(mAdvanceView)
                    }
                    ITEM_TYPE_IMAGE -> {
                        title.setText(R.string.search_image)
                        ViewUtils.removeFromParent(mImageView)
                        content.addView(mImageView)
                    }
                }
            }
            return SimpleHolder(view!!)
        }

        override fun onBindViewHolder(holder: SimpleHolder, position: Int) {
            if (holder.itemViewType == ITEM_TYPE_ACTION) {
                mAction!!.selectTab(mAction!!.getTabAt(mSearchMode))
            }
        }

        override fun getItemId(position: Int): Long = getItemViewType(position).toLong()
    }

    companion object {
        const val SEARCH_MODE_NORMAL = 0
        const val SEARCH_MODE_IMAGE = 1
        private const val STATE_KEY_SUPER = "super"
        private const val STATE_KEY_SEARCH_MODE = "search_mode"
        private const val STATE_KEY_ENABLE_ADVANCE = "enable_advance"
        private const val ITEM_TYPE_NORMAL = 0
        private const val ITEM_TYPE_NORMAL_ADVANCE = 1
        private const val ITEM_TYPE_IMAGE = 2
        private const val ITEM_TYPE_ACTION = 3
        private const val ADVANCED_POSITION = 2
    }
}
