/*
 * A TextView that always runs its marquee animation.
 *
 * Driver names and descriptions imported from AdrenoTools packages are
 * frequently longer than the card, and the Eden driver screen scrolls them
 * instead of cutting them off.  A plain TextView only starts the marquee
 * while it is focused, which never happens inside a RecyclerView, so
 * isFocused() is pinned to true here.
 */

package com.max2idea.android.limbo.driver;

import android.content.Context;
import android.text.TextUtils;
import android.util.AttributeSet;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatTextView;

public class MarqueeTextView extends AppCompatTextView {

    public MarqueeTextView(@NonNull Context context) {
        this(context, null);
    }

    public MarqueeTextView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setSingleLine(true);
        setEllipsize(TextUtils.TruncateAt.MARQUEE);
        setMarqueeRepeatLimit(-1);
        setHorizontallyScrolling(true);
    }

    @Override
    public boolean isFocused() {
        /* A TextView only scrolls its marquee while focused.  Cards inside a
         * RecyclerView never receive focus one by one, so report focused
         * unconditionally; this does not change the real focus state. */
        return true;
    }
}
