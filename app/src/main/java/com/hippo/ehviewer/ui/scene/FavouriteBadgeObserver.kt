package com.hippo.ehviewer.ui.scene

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.FavouriteStatusRouter

internal class FavouriteBadgeObserver(private val refresh: (Long?) -> Unit) : DefaultLifecycleObserver {
    private val listener = FavouriteStatusRouter.Listener { gid, _ -> refresh(gid) }

    override fun onStart(owner: LifecycleOwner) {
        EhApplication.favouriteStatusRouter.addListener(listener)
        refresh(null)
    }

    override fun onStop(owner: LifecycleOwner) {
        EhApplication.favouriteStatusRouter.removeListener(listener)
    }
}
