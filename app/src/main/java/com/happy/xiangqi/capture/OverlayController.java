package com.happy.xiangqi.capture;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.ScaleXSpan;
import android.util.Log;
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
 * Overlay windows: one small always-on-top bubble that both triggers a capture and reports the
 * recommended move. Tapping it runs the pipeline; dragging it moves it out of the way.
 *
 * <p>The advice is text only. It used to cover the screen with the capture and draw the move
 * onto the board, but the move is one line of Chinese notation — putting the game behind a
 * screenshot to show it was more obstruction than help, and the piece marks were the part
 * that needed checking, which the calibration screen already does properly.
 */
public class OverlayController {

    /** How long a recommendation (or an error) stays in the caption before reverting. */
    private static final long ADVICE_RESET_MS = 10_000L;

    private final Context context;
    private final Runnable onCaptureTapped;
    private final WindowManager wm;
    private final Settings settings;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private View button;
    private TextView status;

    /** Reverts the caption to the idle prompt once the advice has been up for ten seconds. */
    private final Runnable resetAdvice = () -> {
        if (status != null) {
            status.setText("点击识别");
            Log.d("OverlayController", "caption reset after " + ADVICE_RESET_MS + "ms");
        }
    };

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

        // One bubble does both jobs: it says "点击识别" before the first capture, shows the move
        // afterwards, and every tap on it starts the next capture. There is no separate button.
        TextView st = new TextView(context);
        st.setText("点击识别");
        st.setTextColor(Color.WHITE);
        st.setTextSize(13f);
        st.setGravity(Gravity.CENTER);
        st.setPadding(dp(12), dp(8), dp(12), dp(8));
        st.setBackgroundColor(0xC0202020);
        // The caption also carries error text ("识别有误：…"), which can be a whole sentence.
        // Bound it to the screen width and let it wrap instead of running off the edge.
        st.setSingleLine(false);
        st.setMaxWidth(context.getResources().getDisplayMetrics().widthPixels - dp(16));
        st.setMinWidth(dp(64));
        st.setMinHeight(dp(40));
        root.addView(st, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));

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

    /** Update the small caption under the button; a pending advice reset is cancelled. */
    public void showBubble(CharSequence text) {
        handler.post(() -> {
            ensureButton();
            handler.removeCallbacks(resetAdvice);
            if (status != null) {
                status.setText(text);
            }
        });
    }

    /** Show a final message (an error) and revert to the prompt after ten seconds. */
    public void showMessage(String text) {
        showTimed(text);
    }

    /**
     * Put {@code text} in the caption, then replace it with "点击识别" after
     * {@link #ADVICE_RESET_MS}. A newer result or a new capture cancels the pending reset.
     */
    private void showTimed(CharSequence text) {
        handler.post(() -> {
            ensureButton();
            handler.removeCallbacks(resetAdvice);
            if (status != null) {
                status.setText(text);
                handler.postDelayed(resetAdvice, ADVICE_RESET_MS);
            }
        });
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
            showMessage("引擎没有给出走法");
            return;
        }
        SpannableStringBuilder sb = new SpannableStringBuilder();
        // Say where the answer came from: with the optional server turned on, a silent fallback
        // to the local engine looks identical to a working server, so the caption carries the
        // source instead of leaving the user to guess.
        if (analysis.fromServer) {
            sb.append("【远程】");
        }
        sb.append("推荐：").append(best.chinese).append(' ').append(best.scoreText());
        MoveAdvice alt = firstAlternative(analysis);
        if (alt != null) {
            sb.append("　备选：").append(alt.chinese).append(' ').append(alt.scoreText());
        }
        if (analysis.fen != null && !analysis.fen.isEmpty() && settings.isShowFen()) {
            sb.append('\n');
            int start = sb.length();
            sb.append(analysis.fen);
            sb.setSpan(new RelativeSizeSpan(0.85f), start, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new ScaleXSpan(0.8f), start, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        showTimed(sb);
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
        handler.removeCallbacksAndMessages(null);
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
