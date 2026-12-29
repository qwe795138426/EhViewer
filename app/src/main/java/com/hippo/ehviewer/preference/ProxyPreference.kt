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
package com.hippo.ehviewer.preference

import android.content.Context
import android.content.DialogInterface
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import android.widget.EditText
import com.hippo.ehviewer.widget.ReaderOption
import androidx.appcompat.app.AlertDialog
import com.google.android.material.textfield.TextInputLayout
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhProxySelector
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.network.InetValidator
import com.hippo.preference.DialogPreference
import com.hippo.yorozuya.MathUtils

class ProxyPreference(
    context: Context,
    attrs: AttributeSet? = null,
) : DialogPreference(context, attrs),
    View.OnClickListener {
    private var mType: ReaderOption? = null
    private var mIpInputLayout: TextInputLayout? = null
    private var mIp: EditText? = null
    private var mPortInputLayout: TextInputLayout? = null
    private var mPort: EditText? = null
    private val mArray: Array<String> = context.resources.getStringArray(R.array.proxy_types)

    init {
        dialogLayoutResource = R.layout.preference_dialog_proxy
        updateSummary(Settings.proxyType, Settings.proxyIp, Settings.proxyPort)
    }

    private fun getProxyTypeText(type: Int): String = mArray[MathUtils.clamp(type, 0, mArray.size - 1)]

    private fun updateSummary(type: Int, ip: String?, port: Int) {
        var type1 = type
        if ((type1 == EhProxySelector.TYPE_HTTP || type1 == EhProxySelector.TYPE_SOCKS) &&
            (TextUtils.isEmpty(ip) || !InetValidator.isValidInetPort(port))
        ) {
            type1 = EhProxySelector.TYPE_SYSTEM
        }
        summary = if (type1 == EhProxySelector.TYPE_HTTP || type1 == EhProxySelector.TYPE_SOCKS) {
            val context = context
            context.getString(
                R.string.settings_advanced_proxy_summary_1,
                getProxyTypeText(type1),
                ip,
                port,
            )
        } else {
            val context = context
            context.getString(
                R.string.settings_advanced_proxy_summary_2,
                getProxyTypeText(type1),
            )
        }
    }

    override fun onPrepareDialogBuilder(builder: AlertDialog.Builder) {
        super.onPrepareDialogBuilder(builder)
        builder.setNegativeButton(android.R.string.cancel, null)
        builder.setPositiveButton(android.R.string.ok, null)
    }

    override fun onBindDialogView(view: View) {
        super.onBindDialogView(view)
        val choice = view.findViewById<ReaderOption>(R.id.type)
        mType = choice
        mIpInputLayout = view.findViewById(R.id.ip_input_layout)
        mIp = view.findViewById(R.id.ip)
        mPortInputLayout = view.findViewById(R.id.port_input_layout)
        mPort = view.findViewById(R.id.port)
        fun updateFields() {
            val custom = choice.selection == EhProxySelector.TYPE_HTTP || choice.selection == EhProxySelector.TYPE_SOCKS
            mIpInputLayout?.visibility = if (custom) View.VISIBLE else View.GONE
            mPortInputLayout?.visibility = if (custom) View.VISIBLE else View.GONE
        }
        val initial = Settings.proxyType.takeIf { it in mArray.indices } ?: EhProxySelector.TYPE_SYSTEM
        choice.bind(R.array.proxy_types, initial, ::updateFields)
        updateFields()
        mIp!!.setText(Settings.proxyIp)
        mPort!!.setText(Settings.proxyPort.takeIf { InetValidator.isValidInetPort(it) }?.toString())
    }

    override fun onDialogCreated(dialog: AlertDialog) {
        super.onDialogCreated(dialog)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(this)
    }

    override fun onDialogClosed(positiveResult: Boolean) {
        super.onDialogClosed(positiveResult)
        mType = null
        mIpInputLayout = null
        mIp = null
        mPortInputLayout = null
        mPort = null
    }

    override fun onClick(v: View) {
        val dialog = dialog
        val context: Context = context
        if (null == dialog || null == mType || null == mIpInputLayout || null == mIp || null == mPortInputLayout || null == mPort) {
            return
        }
        val type = mType!!.selection
        // A system/direct selection does not edit previously saved custom credentials.
        if (type != EhProxySelector.TYPE_HTTP && type != EhProxySelector.TYPE_SOCKS) {
            Settings.putProxyType(type)
            updateSummary(type, Settings.proxyIp, Settings.proxyPort)
            EhApplication.ehProxySelector.updateProxy()
            dialog.dismiss()
            return
        }
        val ip = mIp!!.text.toString().trim { it <= ' ' }
        if (ip.isEmpty()) {
            mIpInputLayout!!.error = context.getString(R.string.text_is_empty)
            mIp!!.requestFocus()
            return
        }
        mIpInputLayout!!.error = null
        val raw = mPort!!.text.toString().trim()
        val port = raw.toIntOrNull()
        if (port == null || !InetValidator.isValidInetPort(port)) {
            mPortInputLayout!!.error = context.getString(if (raw.isEmpty()) R.string.text_is_empty else R.string.proxy_invalid_port)
            mPort!!.requestFocus()
            return
        }
        mPortInputLayout!!.error = null
        Settings.putProxyType(type)
        Settings.putProxyIp(ip)
        Settings.putProxyPort(port)
        updateSummary(type, ip, port)
        EhApplication.ehProxySelector.updateProxy()
        dialog.dismiss()
    }
}
