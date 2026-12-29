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

package com.hippo.glgallery;

import androidx.annotation.NonNull;

import com.hippo.glview.image.ImageTexture;
import com.hippo.glview.image.ImageWrapper;
import com.hippo.glview.view.GLRootView;

public class SimpleAdapter extends GalleryView.Adapter implements GalleryProvider.Listener {
    private final GalleryProvider mProvider;
    private final ImageTexture.Uploader mUploader;

    public SimpleAdapter(@NonNull GLRootView glRootView, @NonNull GalleryProvider provider) {
        mProvider = provider;
        mUploader = new ImageTexture.Uploader(glRootView);
    }

    public void clearUploader() {
        mUploader.clear();
    }

    @Override
    public void onViewport(int first, int last) {
        for (int i = 0; i < mGalleryView.getComponentCount(); ++i) {
            if (mGalleryView.getComponent(i) instanceof GalleryPageView page) {
                int index = page.getIndex();
                page.setInViewport(index >= first && index <= last);
            }
        }
        mProvider.onViewport(first, last);
    }

    @Override
    public void onBind(GalleryPageView view, int index) {
        view.resetPage();
        ImageWrapper cached = mProvider.acquireCachedImage(index);
        if (cached != null) {
            showImage(view, cached);
        } else {
            mProvider.bindPage(index);
        }
    }

    @Override
    public void onUnbind(GalleryPageView view, int index) {
        mProvider.cancelRequest(index);
        view.resetPage();
    }

    @Override
    public int size() {
        return mProvider.getSize();
    }

    @Override
    public void onDataChanged() {
        mGalleryView.onDataChanged();
    }

    @Override
    public void onPageStart(int index, boolean force) {
        GalleryPageView page = findPageByIndex(index);
        if (page != null && (force || page.isError())) {
            page.restartLoading();
        }
    }

    @Override
    public void onPagePercent(int index, float percent) {
        GalleryPageView page = findPageByIndex(index);
        if (page != null) {
            page.setTransferProgress(percent);
        }
    }

    protected void onImageShown(int index) {
    }

    private void showImage(GalleryPageView page, ImageWrapper image) {
        ImageTexture texture = new ImageTexture(image);
        mUploader.addTexture(texture);
        page.showImage(texture);
        onImageShown(page.getIndex());
    }

    @Override
    public void onPageSucceed(int index, ImageWrapper image) {
        GalleryPageView page = findPageByIndex(index);
        if (page != null && !page.isLoaded() && !page.isError()) {
            if (image.obtain()) {
                showImage(page, image);
            }
        }
    }

    @Override
    public void onPageFailed(int index, String error) {
        GalleryPageView page = findPageByIndex(index);
        if (page != null && !page.isLoaded() && !page.isError()) {
            page.showError(error, mGalleryView);
        }
    }

    @Override
    public void onDataChanged(int index) {
        GalleryPageView page = findPageByIndex(index);
        if (page != null) {
            page.restartLoading();
            mProvider.request(index);
        }
    }

    @Override
    public boolean isPageLoaded(int index) {
        GalleryPageView page = findPageByIndex(index);
        return page != null && page.isLoaded();
    }

    private GalleryPageView findPageByIndex(int index) {
        return mGalleryView != null ? mGalleryView.findPageByIndex(index) : null;
    }
}
