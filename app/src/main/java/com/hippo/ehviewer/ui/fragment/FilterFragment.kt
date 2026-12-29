/*
 * Copyright 2022 Moedog
 *
 * This file is part of EhViewer
 *
 * EhViewer is free software: you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * EhViewer is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with EhViewer.
 * If not, see <https://www.gnu.org/licenses/>.
 */
package com.hippo.ehviewer.ui.fragment

import android.annotation.SuppressLint
import android.content.DialogInterface
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import com.hippo.ehviewer.widget.ReaderOption
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.ContextCompat
import androidx.core.view.MenuProvider
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.textfield.TextInputLayout
import com.hippo.easyrecyclerview.EasyRecyclerView
import com.hippo.easyrecyclerview.LinearDividerItemDecoration
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhFilter
import com.hippo.ehviewer.dao.Filter
import com.hippo.ehviewer.ui.LocalActions
import com.hippo.view.ViewTransition
import com.hippo.yorozuya.LayoutUtils
import com.hippo.yorozuya.ViewUtils
import rikka.core.res.resolveColor

class FilterFragment : BaseFragment() {
    private var mViewTransition: ViewTransition? = null
    private var mAdapter: FilterAdapter = FilterAdapter()
    private var mFilterList = emptyList<Filter>()
    private val mMenuProvider: MenuProvider = FilterMenuProvider()

    inner class FilterMenuProvider : MenuProvider {
        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            menuInflater.inflate(R.menu.activity_filter, menu)
        }

        override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
            val itemId = menuItem.itemId
            if (itemId == R.id.action_tip) {
                showTipDialog()
                return true
            }
            return false
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        val view = inflater.inflate(R.layout.activity_filter, container, false)
        val recyclerView: RecyclerView =
            ViewUtils.`$$`(view, R.id.recycler_view) as EasyRecyclerView
        val tip = ViewUtils.`$$`(view, R.id.tip) as TextView
        mViewTransition = ViewTransition(recyclerView, tip)
        val fab = view.findViewById<FloatingActionButton>(R.id.fab)
        val drawable = ContextCompat.getDrawable(requireActivity(), R.drawable.big_filter)
        drawable!!.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
        tip.setCompoundDrawables(null, drawable, null, null)
        mAdapter.setHasStableIds(true)
        recyclerView.adapter = mAdapter
        recyclerView.clipToPadding = false
        recyclerView.clipChildren = false
        val decoration = LinearDividerItemDecoration(
            LinearDividerItemDecoration.VERTICAL,
            requireActivity().theme.resolveColor(R.attr.dividerColor),
            LayoutUtils.dp2pix(requireActivity(), 1f),
        )
        decoration.setShowLastDivider(true)
        recyclerView.addItemDecoration(decoration)
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        recyclerView.setHasFixedSize(true)
        val defaultItemAnimator = recyclerView.itemAnimator as DefaultItemAnimator?
        defaultItemAnimator?.supportsChangeAnimations = false
        fab.setOnClickListener { showAddFilterDialog() }
        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        editRules()
        requireActivity().addMenuProvider(mMenuProvider)
    }

    private fun updateView(animation: Boolean) {
        if (null == mViewTransition) {
            return
        }
        if (0 == mFilterList.size) {
            mViewTransition!!.showView(1, animation)
        } else {
            mViewTransition!!.showView(0, animation)
        }
    }

    override fun onDestroyView() {
        view?.findViewById<RecyclerView>(R.id.recycler_view)?.adapter = null
        super.onDestroyView()
        mViewTransition = null
        requireActivity().removeMenuProvider(mMenuProvider)
    }

    private fun showTipDialog() {
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.filter)
            .setMessage(R.string.filter_tip)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showAddFilterDialog() {
        val dialog = MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.add_filter)
            .setView(R.layout.dialog_add_filter)
            .setPositiveButton(R.string.add, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        AddFilterDialogHelper(dialog)
    }

    private fun showDeleteFilterDialog(filter: Filter) {
        val message = getString(R.string.delete_filter, filter.text)
        MaterialAlertDialogBuilder(requireActivity())
            .setMessage(message)
            .setPositiveButton(R.string.delete) { _: DialogInterface?, which: Int ->
                if (DialogInterface.BUTTON_POSITIVE != which) {
                    return@setPositiveButton
                }
                editRules({ EhFilter.deleteFilter(filter); true })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun getFragmentTitle(): Int = R.string.filter

    private class FilterHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val checkbox: MaterialCheckBox? = itemView.findViewById(R.id.checkbox)
        val text: TextView? = itemView.findViewById(R.id.text)
        val delete: ImageView? = itemView.findViewById(R.id.delete)
    }

    private inner class AddFilterDialogHelper(dialog: AlertDialog) : View.OnClickListener {
        private var mDialog: AlertDialog = dialog
        private val modeChoice = dialog.findViewById<ReaderOption>(R.id.spinner)!!.apply {
            bind(R.array.filter_entries, 0)
        }
        private var mInputLayout: TextInputLayout = ViewUtils.`$$`(dialog, R.id.text_input_layout) as TextInputLayout
        private var mEditText: EditText = mInputLayout.editText!!

        init {
            val button: View? = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            button?.setOnClickListener(this)
        }

        override fun onClick(v: View) {
            val text = mEditText.text.toString().trim { it <= ' ' }
            if (TextUtils.isEmpty(text)) {
                mInputLayout.error = getString(R.string.text_is_empty)
                return
            } else {
                mInputLayout.error = null
            }
            val mode = modeChoice.selection
            val filter = Filter()
            filter.mode = mode
            filter.text = text
            v.isEnabled = false
            mEditText.isEnabled = false
            modeChoice.isEnabled = false
            editRules({ EhFilter.addFilter(filter) }) { result ->
                if (!mDialog.isShowing) return@editRules
                if (result.getOrNull() == true) {
                    mDialog.dismiss()
                } else {
                    v.isEnabled = true
                    mEditText.isEnabled = true
                    modeChoice.isEnabled = true
                    mInputLayout.error = getString(if (result.isFailure) R.string.filter_save_failed else R.string.label_text_exist)
                }
            }
        }
    }

    private inner class FilterAdapter : RecyclerView.Adapter<FilterHolder>() {
        override fun getItemViewType(position: Int): Int = if (mFilterList[position].mode == MODE_HEADER) {
            TYPE_HEADER
        } else {
            TYPE_ITEM
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FilterHolder {
            val layoutId: Int = when (viewType) {
                TYPE_ITEM -> R.layout.item_filter
                TYPE_HEADER -> R.layout.item_filter_header
                else -> R.layout.item_filter
            }
            return FilterHolder(layoutInflater.inflate(layoutId, parent, false))
        }

        override fun onBindViewHolder(holder: FilterHolder, position: Int) {
            val filter = mFilterList[position]
            if (MODE_HEADER == filter.mode) {
                holder.text?.text = filter.text
            } else {
                holder.checkbox?.text = if (Settings.showTagTranslations) EhFilter.applyTranslation(filter) else filter.text
                holder.checkbox?.isChecked = filter.enable!!
                holder.itemView.setOnClickListener {
                    editRules({ EhFilter.triggerFilter(filter); true })
                }
                holder.delete?.setOnClickListener { showDeleteFilterDialog(filter) }
            }
        }

        override fun getItemCount(): Int = mFilterList.size

        override fun getItemId(position: Int): Long = run {
            val filter = mFilterList[position]
            if (filter.id != null) {
                (filter.text.hashCode() shr filter.mode) + filter.id!!
            } else {
                (filter.text.hashCode() shr filter.mode).toLong()
            }
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun editRules(change: () -> Boolean = { true }, complete: ((Result<Boolean>) -> Unit)? = null) {
        val target = view
        LocalActions.submit({ change() to EhFilter.snapshot() }) { result ->
            if (target == null || view !== target) return@submit
            result.onSuccess { (_, groups) ->
                val headers = intArrayOf(R.string.filter_title, R.string.filter_uploader, R.string.filter_tag,
                    R.string.filter_tag_namespace, R.string.filter_commenter, R.string.filter_comment)
                mFilterList = buildList {
                    groups.forEachIndexed { mode, rows ->
                        if (rows.isNotEmpty()) {
                            add(Filter(mode = MODE_HEADER, text = getString(headers[mode])))
                            addAll(rows)
                        }
                    }
                }
                mAdapter.notifyDataSetChanged()
                updateView(true)
            }
            if (result.isFailure && complete == null) {
                Toast.makeText(requireContext(), R.string.filter_save_failed, Toast.LENGTH_LONG).show()
            }
            complete?.invoke(result.map { it.first })
        }
    }

    companion object {
        private const val MODE_HEADER = -1
        private const val TYPE_ITEM = 0
        private const val TYPE_HEADER = 1
    }
}
