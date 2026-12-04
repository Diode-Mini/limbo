/*
Copyright (C) Max Kastanas 2012

 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA  02111-1307  USA
 *
 */
package com.max2idea.android.limbo.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

import com.limbo.emu.lib.R;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * 这个界面的所有动效原语。
 *
 * 全部使用三次贝塞尔曲线，没有一条是匀速的：线性时间看起来像机械开关，
 * 而不对称曲线（起步快、收尾长）才像有质量的物体。这里只有四条曲线，
 * 都取自 Material 3 的 motion spec，外加一条带回弹的曲线用在“松手”这一处。
 *
 * 时长也刻意不对称：展开/进入比收起/退出慢，因为人眼对“出现”的容错
 * 比对“消失”高，反过来会显得拖泥带水。
 *
 * 注意：ValueAnimator 遵守系统的“动画时长缩放”设置，用户在开发者选项或
 * 无障碍里把动画关掉时，这里的一切会自动退化为瞬时完成，不需要额外判断。
 */
public final class Motion {

    /** M3 emphasized-decelerate：起步快，收尾很长很软。用于展开、进入。 */
    public static final Interpolator DECELERATE = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);

    /** M3 emphasized-accelerate：慢慢起步，果断离开。用于收起、退出。 */
    public static final Interpolator ACCELERATE = new PathInterpolator(0.3f, 0f, 0.8f, 0.15f);

    /** 回弹曲线，终点处轻微过冲，用来模拟“松手弹回”而不是匀速缩回。 */
    public static final Interpolator SPRING = new PathInterpolator(0.34f, 1.56f, 0.64f, 1f);

    /** 卡片逐条入场：单条时长、相邻两条的间隔。 */
    private static final int ENTER_MS = 280;
    private static final int ENTER_STAGGER_MS = 24;
    /** 底部导航切页。比 ENTER_MS 短：用户已经知道自己要去哪了。 */
    private static final int PAGE_MS = 200;

    /** 展开比收起慢：出现要柔和，消失要利落。 */
    private static final int EXPAND_MS = 280;
    private static final int COLLAPSE_MS = 200;

    /** 按下要跟手（短），弹回要能被看见（长）。 */
    private static final int PRESS_DOWN_MS = 90;
    private static final int PRESS_UP_MS = 260;

    /** 正在跑的折叠动画，用于打断——用户连点时从当前高度接着走，不跳回 0。 */
    private static final Map<View, ValueAnimator> RUNNING = new WeakHashMap<>();

    /** 折叠状态。以“目标状态”记录，动画中途被打断时以最后一次意图为准。 */
    private static final Map<View, Boolean> EXPANDED = new WeakHashMap<>();

    /**
     * 全局总闸。关掉之后每个方法都直接跳到终态，行为跟加动效之前一模一样。
     *
     * <p>这个值是静态的、进程启动时由 {@code LimboApplication} 按设置写一次，
     * 之后不再变——所以设置里改完必须重启进程，否则新旧两套行为会混在
     * 同一个界面里。这样做的好处是所有调用点都不用各自查 pref。</p>
     */
    private static boolean enabled = true;

    private Motion() {
    }

    /** 是否启用动效。低性能设备上关掉它可以省下每一帧的测量、布局和重绘。 */
    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    /**
     * 首屏卡片逐条浮入：整组共用一个节奏，靠 startDelay 递进，
     * 而不是给每条不同的时长——时长一致才有“同一批东西”的感觉。
     */
    public static void staggerIn(ViewGroup container) {
        if (!enabled) {
            return;
        }
        float offset = 12f * container.getResources().getDisplayMetrics().density;
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) {
                continue;
            }
            child.setAlpha(0f);
            child.setTranslationY(offset);
            child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(i * (long) ENTER_STAGGER_MS)
                    .setDuration(ENTER_MS)
                    .setInterpolator(DECELERATE)
                    .start();
        }
    }

    /**
     * 底部导航切页：整页从下方 6dp 浮起并淡入。
     *
     * <p>比首屏卡片（280ms）短得多——切页是用户主动发起的、有明确目的的动作，
     * 过渡时间一长就成了等待。方向固定朝上，跟"新内容从下面来"的空间感一致。</p>
     */
    public static void pageIn(final View page) {
        if (!enabled) {
            return;
        }
        final float offset = 6f * page.getResources().getDisplayMetrics().density;
        page.animate().cancel();
        page.setAlpha(0f);
        page.setTranslationY(offset);
        page.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(PAGE_MS)
                .setInterpolator(DECELERATE)
                .start();
        // 初值是透明的，动画没跑起来整页就是空的，到点直接摆正
        page.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (page.getAlpha() < 1f) {
                    page.setAlpha(1f);
                    page.setTranslationY(0f);
                }
            }
        }, PAGE_MS + 80L);
    }

    /** 折叠区的展开/收起，返回展开后的状态。 */
    public static boolean toggleSection(View content) {
        Boolean known = EXPANDED.get(content);
        // 首次点击时还没记录过状态，以当前可见性为准
        boolean expanded = known != null ? known : content.getVisibility() == View.VISIBLE;
        if (!enabled) {
            // 降级：加动效之前就是一句 setVisibility，高度由 wrap_content 自己撑
            ViewGroup.LayoutParams lp = content.getLayoutParams();
            if (lp != null) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            }
            content.setAlpha(1f);
            content.setVisibility(expanded ? View.GONE : View.VISIBLE);
            EXPANDED.put(content, !expanded);
            return !expanded;
        }
        if (expanded) {
            collapse(content);
        } else {
            expand(content);
        }
        return !expanded;
    }

    public static void expand(View v) {
        EXPANDED.put(v, Boolean.TRUE);
        cancel(v);

        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (!enabled) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            v.setAlpha(1f);
            v.setVisibility(View.VISIBLE);
            v.requestLayout();
            return;
        }

        int target = measureHeight(v);
        if (target <= 0) {
            // 还没量过又量不出来：直接显示，别拿 0 高度去动画
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            v.setVisibility(View.VISIBLE);
            v.setAlpha(1f);
            v.requestLayout();
            return;
        }

        // 从 GONE 展开时 alpha 必须从 0 起；动画中途反悔则从当前不透明度接着走
        boolean wasShown = v.getVisibility() == View.VISIBLE;
        float alphaFrom = wasShown ? v.getAlpha() : 0f;
        int from = wasShown ? currentHeight(v) : 0;

        lp.height = from;
        v.setAlpha(alphaFrom);
        v.setVisibility(View.VISIBLE);
        v.requestLayout();

        animateHeight(v, from, target, alphaFrom, 1f, EXPAND_MS, DECELERATE, false);
    }

    public static void collapse(View v) {
        EXPANDED.put(v, Boolean.FALSE);
        cancel(v);

        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (!enabled) {
            if (lp != null) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            }
            v.setAlpha(1f);
            v.setVisibility(View.GONE);
            return;
        }

        if (v.getVisibility() != View.VISIBLE) {
            return;
        }
        int from = currentHeight(v);
        if (from <= 0) {
            // 还没布局过（或高度未知），没有可收的东西
            v.setVisibility(View.GONE);
            if (lp != null) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            }
            return;
        }
        animateHeight(v, from, 0, v.getAlpha(), 0f, COLLAPSE_MS, ACCELERATE, true);
    }

    /**
     * 当前高度。动画进行中时以 layoutParams 里正在写的高度为准——
     * getHeight() 要等下一次 layout 才更新，连点时会差一帧。
     */
    private static int currentHeight(View v) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null && lp.height > 0) {
            return lp.height;
        }
        return Math.max(0, v.getHeight());
    }

    /**
     * 高度 + 透明度用同一个 ValueAnimator 驱动：两条曲线完全同步，
     * 不会出现“已经展开完但字还是半透明”的错位。
     */
    private static void animateHeight(final View v, final int from, final int to,
                                      final float alphaFrom, final float alphaTo,
                                      int duration, Interpolator curve,
                                      final boolean goneAtEnd) {
        final ViewGroup.LayoutParams lp = v.getLayoutParams();
        final boolean[] cancelled = {false};

        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(duration);
        animator.setInterpolator(curve);
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                float f = animation.getAnimatedFraction();
                lp.height = Math.round(from + (to - from) * f);
                v.setAlpha(alphaFrom + (alphaTo - alphaFrom) * f);
                v.requestLayout();
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                RUNNING.remove(v);
                if (cancelled[0]) {
                    // 被打断：高度保持在当前帧，交给下一个动画接着走
                    return;
                }
                // 动画结束后回到 wrap_content，之后内容增减才能正常撑开
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                v.setAlpha(1f);
                if (goneAtEnd) {
                    v.setVisibility(View.GONE);
                }
                v.requestLayout();
            }
        });

        RUNNING.put(v, animator);
        animator.start();
    }

    private static void cancel(View v) {
        ValueAnimator running = RUNNING.remove(v);
        if (running != null && running.isRunning()) {
            running.cancel();
        }
    }

    /**
     * 量出折叠区完全展开时的高度。父容器此刻可能还没布局（宽度为 0），
     * 那就退回到屏幕宽度，至少保证首帧展开时不跳。
     */
    private static int measureHeight(View v) {
        int width = 0;
        if (v.getParent() instanceof View) {
            View parent = (View) v.getParent();
            width = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
        }
        if (width <= 0) {
            width = v.getResources().getDisplayMetrics().widthPixels
                    - v.getPaddingLeft() - v.getPaddingRight();
        }
        v.measure(View.MeasureSpec.makeMeasureSpec(Math.max(0, width), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return v.getMeasuredHeight();
    }

    /**
     * 按钮按压反馈：按下 0.92 缩一下，松手用回弹曲线弹回 1.0。
     * 只改 scale，不消费事件，涟漪和 OnClickListener 都照常工作。
     */
    public static void pressFeedback(View... views) {
        if (!enabled) {
            // 降级：连 OnTouchListener 都不挂，手指按下去只有原来的涟漪
            return;
        }
        for (final View v : views) {
            v.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View view, MotionEvent event) {
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            view.animate().cancel();
                            view.animate()
                                    .scaleX(0.92f)
                                    .scaleY(0.92f)
                                    .setDuration(PRESS_DOWN_MS)
                                    .setInterpolator(DECELERATE)
                                    .start();
                            break;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            view.animate().cancel();
                            view.animate()
                                    .scaleX(1f)
                                    .scaleY(1f)
                                    .setDuration(PRESS_UP_MS)
                                    .setInterpolator(SPRING)
                                    .start();
                            break;
                        default:
                            break;
                    }
                    return false;
                }
            });
        }
    }

    /** 状态图标换图时轻弹一下，让“开机/关机”这个瞬间有落点。 */
    public static void pulse(final View v) {
        if (!enabled) {
            return;
        }
        v.animate().cancel();
        v.setScaleX(1f);
        v.setScaleY(1f);
        v.animate()
                .scaleX(1.12f)
                .scaleY(1.12f)
                .setDuration(110)
                .setInterpolator(DECELERATE)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        v.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(220)
                                .setInterpolator(SPRING)
                                .start();
                    }
                })
                .start();
    }

    /**
     * 状态文字切换：旧的先淡出并向上让位，换字后再落回来。
     * 直接 setText 会硬切，两个词长度不同时尤其突兀。
     */
    public static void swapText(final TextView tv, final CharSequence text) {
        if (TextUtils.equals(tv.getText(), text)) {
            return;
        }
        if (!enabled) {
            tv.setText(text);
            return;
        }
        final float density = tv.getResources().getDisplayMetrics().density;
        tv.animate().cancel();
        tv.animate()
                .alpha(0f)
                .translationY(-4f * density)
                .setDuration(110)
                .setInterpolator(ACCELERATE)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        tv.setText(text);
                        // 旧字往上走，新字就从另一边进来
                        tv.setTranslationY(6f * density);
                        tv.animate()
                                .alpha(1f)
                                .translationY(0f)
                                .setDuration(190)
                                .setInterpolator(DECELERATE)
                                .start();
                    }
                })
                .start();
    }

}
