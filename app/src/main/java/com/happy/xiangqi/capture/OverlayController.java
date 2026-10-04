package com.happy.xiangqi.capture;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.engine.MoveAdvice;

/**
 * Overlay windows: a small always-on-top button that triggers a capture, plus a card that
 * reports the recommended move.
 *
 * <p>The advice is text only. It used to cover the screen with the capture and draw the move
 * onto the board, but the move is one line of Chinese notation — putting the game behind a
 * screenshot to show it was more obstruction than help, and the piece marks were the part
 * that needed checking, which the calibration screen already does properly.
 */
public class OverlayController {

    private static final long DISMISS_MS = 9000L;

    private final Context context;
    private final Runnable onCaptureTapped;
    private final WindowManager wm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private View button;
    private TextView status;
    private FrameLayout adviceLayer;

    private float downX;
    private float downY;
    private int startX;
    private int startY;
    private boolean moved;

    public OverlayController(Context context, Runnable onCaptureTapped) {
        this.context = context;
        this.onCaptureTapped = onCaptureTapped;
        this.wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        this.density = context.getResources().getDisplayMetrics().density;
    }

    /**
     * The always-on-top capture button. Draggable so the user can move it out of the way,
     * and tappable to run the pipeline.
     */
    @SuppressLint("ClickableViewAccessibility")
    public void ensureButton() {
        if (button != null) {
            return;
        }
        FrameLayout root = new FrameLayout(context);

        TextView btn = new TextView(context);
        btn.setText("支招");
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(15f);
        btn.setGravity(Gravity.CENTER);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setBackgroundResource(android.R.drawable.btn_default);
        btn.setPadding(dp(12), dp(10), dp(12), dp(10));
        root.addView(btn, new FrameLayout.LayoutParams(dp(64), dp(48)));

        TextView st = new TextView(context);
        st.setText("点击识别");
        st.setTextColor(Color.WHITE);
        st.setTextSize(11f);
        st.setPadding(dp(6), dp(4), dp(6), dp(4));
        st.setBackgroundColor(0xC0202020);
        FrameLayout.LayoutParams stParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        stParams.topMargin = dp(50);
        root.addView(st, stParams);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                android.graphics.PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(6);
        lp.y = dp(140);

        root.setOnTouchListener((v, ev) -> {
            switch (ev.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int dx = (int) (ev.getRawX() - downX);
                    int dy = (int) (ev.getRawY() - downY);
                    if (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4)) {
                        moved = true;
                    }
                    lp.x = startX + dx;
                    lp.y = startY + dy;
                    try {
                        wm.updateViewLayout(root, lp);
                    } catch (Exception ignored) {
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (!moved) {
                        onCaptureTapped.run();
                    }
                    return true;
                default:
                    return false;
            }
        });

        button = root;
        status = st;
        try {
            wm.addView(root, lp);
        } catch (Exception ignored) {
        }
    }

    /** Update the small caption under the button. */
    public void showBubble(String text) {
        handler.post(() -> {
            ensureButton();
            if (status != null) {
                status.setText(text);
            }
        });
    }

    public void showMessage(String text) {
        showBubble(text.length() > 12 ? text.substring(0, 12) : text);
    }

    /** Show the recommended move as text. Replaces whatever was shown before. */
    public void showAdvice(Analysis analysis) {
        handler.post(() -> {
            FrameLayout layer = ensureAdviceLayer();
            if (layer == null) {
                return;
            }
            layer.removeAllViews();
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.bottomMargin = dp(72);
            layer.addView(makeAdviceCard(analysis), lp);
            // auto-dismiss so the advice never sits on top of the game
            layer.postDelayed(this::hideAdvice, DISMISS_MS);
        });
    }

    private View makeAdviceCard(Analysis a) {
        MoveAdvice best = a.best;
        LinearLayoutBox box = new LinearLayoutBox(context);
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(14));
        background.setColor(0xF0121212);
        background.setStroke(dp(1), 0x40FFFFFF);
        box.setBackground(background);
        int pad = dp(18);
        box.setPadding(pad, dp(12), pad, dp(12));

        box.addView(text("推荐走法", 13f, 0xFFB0B0B0, false));
        box.addView(text(best != null ? best.chinese : "—", 30f, Color.WHITE, true));

        StringBuilder meta = new StringBuilder();
        meta.append("评分 ").append(best != null ? best.scoreText() : "—");
        meta.append("   深度 ").append(a.depth);
        meta.append("   ").append(a.elapsedMs).append("ms");
        box.addView(text(meta.toString(), 12f, 0xFF9E9E9E, false));

        if (Advisor.getSettings().isShowAlternatives() && !a.alternatives.isEmpty()) {
            int count = Math.min(3, a.alternatives.size());
            StringBuilder alt = new StringBuilder();
            for (int i = 0; i < count; i++) {
                if (i > 0) {
                    alt.append("   ");
                }
                MoveAdvice advice = a.alternatives.get(i);
                alt.append(advice.chinese).append("(").append(advice.scoreText()).append(")");
            }
            box.addView(text("备选  " + alt, 12f, 0xFFBDBDBD, false));
        }
        return box;
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView tv = new TextView(context);
        tv.setText(s);
        tv.setTextSize(size);
        tv.setTextColor(color);
        if (bold) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return tv;
    }

    private FrameLayout ensureAdviceLayer() {
        if (adviceLayer != null) {
            return adviceLayer;
        }
        FrameLayout layer = new FrameLayout(context);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE |
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                android.graphics.PixelFormat.TRANSLUCENT
        );
        p.gravity = Gravity.TOP | Gravity.START;
        adviceLayer = layer;
        try {
            wm.addView(layer, p);
            return layer;
        } catch (Exception e) {
            return null;
        }
    }

    public void hideAdvice() {
        handler.post(() -> {
            if (adviceLayer != null) {
                try {
                    wm.removeView(adviceLayer);
                } catch (Exception ignored) {
                }
            }
            adviceLayer = null;
        });
    }

    public void destroy() {
        hideAdvice();
        if (button != null) {
            try {
                wm.removeView(button);
            } catch (Exception ignored) {
            }
        }
        button = null;
        status = null;
    }

    private int dp(int v) {
        return (int) (v * density);
    }

    private int overlayType() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        }
        return WindowManager.LayoutParams.TYPE_PHONE;
    }

    /** Vertical box helper so the advice card stacks its lines. */
    private static final class LinearLayoutBox extends android.widget.LinearLayout {
        LinearLayoutBox(Context context) {
            super(context);
            setOrientation(VERTICAL);
        }
    }
}
