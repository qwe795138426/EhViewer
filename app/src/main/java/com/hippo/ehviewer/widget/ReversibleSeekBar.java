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

package com.hippo.ehviewer.widget;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.AppCompatSeekBar;

public class ReversibleSeekBar extends AppCompatSeekBar {
    private boolean mReverse;
    private boolean mTouchActive;
    private boolean mCanceling;

    // Android calls onStopTrackingTouch for both ACTION_UP and ACTION_CANCEL.
    public boolean isCanceling() {
        return mCanceling;
    }

    public void cancelTracking() {
        if (!mTouchActive) return;
        long now = SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
        try {
            onTouchEvent(cancel);
        } finally {
            cancel.recycle();
        }
    }

    public ReversibleSeekBar(Context context) {
        super(context);
    }

    public ReversibleSeekBar(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public ReversibleSeekBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setReverse(boolean reverse) {
        mReverse = reverse;
        invalidate();
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        boolean reverse = mReverse;
        int saveCount = 0;
        if (reverse) {
            saveCount = canvas.save();
            float px = this.getWidth() / 2.0f;
            float py = this.getHeight() / 2.0f;
            canvas.scale(-1, 1, px, py);
        }
        super.draw(canvas);
        if (reverse) {
            canvas.restoreToCount(saveCount);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) mTouchActive = true;
        // A late UP after an interrupted drag would otherwise be treated as a tap.
        if (!mTouchActive) return false;
        mCanceling = action == MotionEvent.ACTION_CANCEL;
        if (mCanceling || action == MotionEvent.ACTION_UP) mTouchActive = false;
        boolean reverse = mReverse;
        float x = event.getX(), y = event.getY();
        if (reverse) event.setLocation(getWidth() - x, y);
        try {
            return super.onTouchEvent(event);
        } finally {
            mCanceling = false;
            if (reverse) event.setLocation(x, y);
        }
    }
}
