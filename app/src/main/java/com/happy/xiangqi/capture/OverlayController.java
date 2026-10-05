package com.happy.xiangqi.capture;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.ScaleXSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.happy.xiangqi.core.Settings;
import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.engine.MoveAdvice;

/**
 * Overlay windows: a small always-on-top button that triggers a capture, plus a caption that
 * reports the recommended move.
 *
 * <p>The advice is text only. It used to cover the screen with the capture and draw the move
 * onto the board, but the move is one line of Chinese notation — putting the game behind a
 * screenshot to show it was more obstruction than help, and the piece marks were the part
 * that needed checking, which the calibration screen already does properly.
 */
public class OverlayController {

    /** Width of the button inside the button window, in dp. */
    private static final int BUTTON_WIDTH_DP = 64;

    private final Context context;
    private final Runnable onCaptureTapped;
    private final WindowManager wm;
    private final Settings settings;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private View button;
    private TextView status;

    private float downX;
    private float downY;
    private int startX;
    private int startY;
    private boolean moved;

    public OverlayController(Context context, Runnable onCaptureTapped) {
        this.context = context;
        this.onCaptureTapped = onCaptureTapped;
        this.wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        this.settings = new Settings(context.getApplicationContext());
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
        FrameLayout.LayoutParams btnParams = new FrameLayout.LayoutParams(
                dp(BUTTON_WIDTH_DP), dp(48));
        btnParams.gravity = Gravity.TOP | Gravity.START;
        root.addView(btn, btnParams);

        TextView st = new TextView(context);
        st.setText("点击识别");
        st.setTextColor(Color.WHITE);
        st.setTextSize(11f);
        st.setPadding(dp(6), dp(4), dp(6), dp(4));
        st.setBackgroundColor(0xC0202020);
        // The caption also carries error text ("识别有误：…"), which can be a whole sentence.
        // Bound it to the screen width and let it wrap instead of running off the edge.
        st.setSingleLine(false);
        st.setMaxWidth(context.getResources().getDisplayMetrics().widthPixels - dp(16));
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
        if (settings.hasFloatingPosition()) {
            // Restore where the user last dragged the button, clamped so a save from another
            // orientation cannot park it entirely off screen.
            lp.x = clampX(settings.getFloatingX());
            lp.y = clampY(settings.getFloatingY());
        } else {
            lp.x = dp(6);
            lp.y = dp(140);
        }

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
                    } else {
                        // Remember the spot so the button comes back where the user left it.
                        settings.setFloatingPosition(lp.x, lp.y);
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
    public void showBubble(CharSequence text) {
        handler.post(() -> {
            ensureButton();
            if (status != null) {
                status.setText(text);
            }
        });
    }

    public void showMessage(String text) {
        // Was truncated to 12 characters, which cut error text like
        // "识别有误：棋盘朝向无法判断…" mid-sentence. The caption now wraps instead.
        showBubble(text);
    }

    /**
     * Show the recommendation in the caption under the floating button: the best move and the
     * MultiPV runner-up on one line, then the FEN of the position that was read. The FEN shares
     * the caption's width, so it is drawn a little smaller and horizontally compressed to stay
     * on a single line rather than wrapping.
     */
    public void showAdvice(Analysis analysis) {
        MoveAdvice best = analysis.best;
        if (best == null || best.chinese == null || best.chinese.isEmpty()) {
            showBubble("引擎没有给出走法");
            return;
        }
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append("推荐：").append(best.chinese).append(' ').append(best.scoreText());
        MoveAdvice alt = firstAlternative(analysis);
        if (alt != null) {
            sb.append("　备选：").append(alt.chinese).append(' ').append(alt.scoreText());
        }
        if (analysis.fen != null && !analysis.fen.isEmpty()) {
            sb.append('\n');
            int start = sb.length();
            sb.append(analysis.fen);
            sb.setSpan(new RelativeSizeSpan(0.85f), start, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ScaleXSpan(0.8f), start, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        showBubble(sb);
    }

    /** The first ranked candidate that differs from the recommended move, or null. */
    private static MoveAdvice firstAlternative(Analysis analysis) {
        MoveAdvice best = analysis.best;
        for (MoveAdvice candidate : analysis.candidates) {
            if (candidate == best || candidate.uci == null || candidate.uci.isEmpty()) {
                continue;
            }
            if (best != null && candidate.uci.equals(best.uci)) {
                continue;
            }
            if (candidate.chinese != null && !candidate.chinese.isEmpty()) {
                return candidate;
            }
        }
        return null;
    }

    public void destroy() {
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

    /** Keep a saved x on screen, leaving at least the 支招 button partly tappable. */
    private int clampX(int x) {
        int screen = context.getResources().getDisplayMetrics().widthPixels;
        return Math.max(0, Math.min(x, screen - dp(48)));
    }

    private int clampY(int y) {
        int screen = context.getResources().getDisplayMetrics().heightPixels;
        return Math.max(0, Math.min(y, screen - dp(48)));
    }

    private int overlayType() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        }
        return WindowManager.LayoutParams.TYPE_PHONE;
    }
}
