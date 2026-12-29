/*
 * Copyright 2019 Hippo Seven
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

package com.hippo.ehviewer;

import android.annotation.SuppressLint;

import com.hippo.ehviewer.client.data.GalleryInfo;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

public class FavouriteStatusRouter {
    private final List<Listener> listeners = new ArrayList<>();

    // Cached page data outlives its view. Index the models, not their adapters or scenes.
    private final ReferenceQueue<GalleryInfo> expired = new ReferenceQueue<>();
    @SuppressLint("UseSparseArrays")
    private final HashMap<Long, List<Row>> rows = new HashMap<>();

    private static final class Row extends WeakReference<GalleryInfo> {
        final long gid;

        Row(GalleryInfo info, ReferenceQueue<GalleryInfo> queue) {
            super(info, queue);
            gid = info.getGid();
        }
    }

    private void prune() {
        Row row;
        while ((row = (Row) expired.poll()) != null) {
            List<Row> group = rows.get(row.gid);
            group.remove(row);
            if (group.isEmpty()) rows.remove(row.gid);
        }
    }

    public void track(GalleryInfo info) {
        prune();
        List<Row> group = rows.get(info.getGid());
        if (group == null) {
            group = new ArrayList<>(1);
            rows.put(info.getGid(), group);
        }
        for (Row row : group) {
            if (row.get() == info) return;
        }
        group.add(new Row(info, expired));
    }

    public void modifyFavourites(long gid, int slot, String name) {
        publish(gid, info -> info.updateFavorite(slot, name));
    }

    public interface Update {
        void applyTo(GalleryInfo info);
    }

    public void publish(long gid, Update update) {
        prune();
        List<Row> group = rows.get(gid);
        if (group != null) {
            for (Row row : group) {
                GalleryInfo info = row.get();
                if (info != null && info.getGid() == gid) update.applyTo(info);
            }
        }

        for (Listener listener : listeners) {
            listener.onModifyFavourites(gid, update);
        }
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public interface Listener {
        void onModifyFavourites(long gid, Update update);
    }
}
