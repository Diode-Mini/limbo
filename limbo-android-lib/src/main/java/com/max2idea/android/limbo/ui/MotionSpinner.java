/*
Copyright (C) Max Kastanas 2012

 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.

 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.

 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA  02111-1307  USA
 *
 */
package com.max2idea.android.limbo.ui;

import android.content.Context;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatSpinner;
import androidx.appcompat.widget.ListPopupWindow;

import com.limbo.emu.lib.R;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 带窗口动画的 Spinner。
 *
 * <p>之前这一版是自己画弹窗（PopupWindow + 自绘 ListView），动画确实能控，
 * 但高度、行高、翻转、滚动条全得自己算，任何一处和系统不同就是“只露一行”“底部半行”。
 * 现在换回系统的 dropdown，只挂一个窗口动画——布局 100% 原版，动效照样有。</p>
 *
 * <p>关键是 {@link ListPopupWindow#setAnimationStyle(int)}：它是 public 的，
 * 内部直接转发 {@code mPopup.setAnimationStyle()}，也就是 {@code windowAnimations}。
 * 而 {@code AppCompatSpinner} 的 {@code mPopup}（DropdownPopup）在<em>构造时</em>就
 * new 好了，不是 show 的时候才建，所以第一次弹出就有动画，不需要等第二轮。</p>
 *
 * <p>反射能成立的前提：{@code AppCompatSpinner} 是 androidx 的类，不是系统类，
 * 它的私有字段不在 Android 9+ 的 hiddenapi 名单里——之前反射
 * {@code android.widget.Spinner.mPopup} 才会被拦。</p>
 *
 * <p>完全反射不到时什么都不做，Spinner 退化成原生行为，选值不受影响。</p>
 */
public class MotionSpinner extends AppCompatSpinner {

    private static final Field POPUP_FIELD;
    private static final Method SET_ANIMATION_STYLE;

    static {
        Field field = null;
        Method method = null;
        try {
            field = AppCompatSpinner.class.getDeclaredField("mPopup");
            field.setAccessible(true);
            method = ListPopupWindow.class.getMethod("setAnimationStyle", int.class);
        } catch (Throwable ignored) {
            // 字段改名 / 方法被裁掉：降级为无动画，不影响功能
        }
        POPUP_FIELD = field;
        SET_ANIMATION_STYLE = method;
    }

    public MotionSpinner(Context context) {
        this(context, null);
    }

    public MotionSpinner(Context context, AttributeSet attrs) {
        this(context, attrs, android.R.attr.spinnerStyle);
    }

    public MotionSpinner(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        applyPopupAnimation();
    }

    @Override
    public boolean performClick() {
        // 键盘、无障碍、代码里的 performClick() 也走这里，顺手再同步一次
        applyPopupAnimation();
        return super.performClick();
    }

    /**
     * 把窗口动画挂到框架的 dropdown 上。
     *
     * <p>总闸关掉时设 0（无动画），行为和加动效之前完全一致。</p>
     */
    private void applyPopupAnimation() {
        if (POPUP_FIELD == null || SET_ANIMATION_STYLE == null) {
            return;
        }
        try {
            Object popup = POPUP_FIELD.get(this);
            if (popup == null) {
                return;
            }
            SET_ANIMATION_STYLE.invoke(popup,
                    Motion.isEnabled() ? R.style.MotionSpinnerPopup : 0);
        } catch (Throwable ignored) {
            // 任何 ROM 上反射被拦都只是没有动画，弹窗本身照常工作
        }
    }
}
