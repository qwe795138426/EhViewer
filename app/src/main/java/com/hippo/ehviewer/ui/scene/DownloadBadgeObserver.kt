package com.hippo.ehviewer.ui.scene

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.hippo.ehviewer.dao.DownloadInfo
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.DownloadManager.DownloadInfoListener

/** A null GID asks the view to recheck attached rows, never to reload its data. */
internal class DownloadBadgeObserver(private val refresh: (Long?) -> Unit) : DefaultLifecycleObserver, DownloadInfoListener {
    override fun onStart(owner: LifecycleOwner) {
        DownloadManager.addDownloadInfoListener(this)
        refresh(null) // Membership may have changed while the view was stopped.
    }

    override fun onStop(owner: LifecycleOwner) {
        DownloadManager.removeDownloadInfoListener(this)
    }

    override fun onAdd(info: DownloadInfo, list: List<DownloadInfo>, position: Int) = refresh(info.gid)
    override fun onRemove(info: DownloadInfo, list: List<DownloadInfo>, position: Int) = refresh(info.gid)
    override fun onReload() = refresh(null) // Batch operations have no individual GIDs.

    // Progress, completion, failure and label changes don't change membership.
    override fun onUpdate(info: DownloadInfo, list: List<DownloadInfo>) = Unit
    override fun onUpdateAll() = Unit
    override fun onChange() = Unit
    override fun onRenameLabel(from: String, to: String) = Unit
    override fun onUpdateLabels() = Unit
}
