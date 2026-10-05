package com.happy.xiangqi.capture;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
 * Overlay windows: a small always-on-top button that triggers a capture, plus a card that
 * reports the recommended move.
 *
 * <p>The advice is text only. It used to cover the screen with the capture and draw the move
 * onto the board, but the move is one line of Chinese notation — putting the game behind a
 * screenshot to show it was more obstruction than help, and the piece marks were the part
 * that needed checking, which the calibration screen already does properly.
 */
public class OverlayController {

    /** Recognition details are long, so the card stays up for a while. */
    private static final long DETAIL_DISMISS_MS = 15000L;

    /** Left edge and width of the 识图 button inside the button window, in dp. */
    private static final int RECOGNISE_LEFT_DP = 68;
    private static final int RECOGNISE_WIDTH_DP = 64;
    /** Left edge of the 记错 button, one more slot along. */
    private static final int WRONG_LEFT_DP = 136;
    /**
     * Gap between a result card and the bottom of the phone, in dp. Both the advice card and the
     * recognition detail card are anchored to the bottom edge so the reading never covers the
     * board, wherever the floating button has been dragged.
     */
    private static final int BOTTOM_MARGIN_DP = 12;

    private final Context context;
    private final Runnable onCaptureTapped;
    private final Runnable onRecogniseTapped;
    private final Runnable onWrongTapped;
    private final WindowManager wm;
    private final Settings settings;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Single pending auto-dismiss; replaced on every new advice so the countdown restarts. */
    private final Runnable dismissAdvice = this::hideAdvice;
    private final float density;

    private View button;
    private TextView status;
    private FrameLayout adviceLayer;

    private float downX;
    private float downY;
    private int startX;
    private int startY;
    private boolean moved;

    public OverlayController(Context context, Runnable onCaptureTapped, Runnable onRecogniseTapped,
                             Runnable onWrongTapped) {
        this.context = context;
        this.onCaptureTapped = onCaptureTapped;
        this.onRecogniseTapped = onRecogniseTapped;
        this.onWrongTapped = onWrongTapped;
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
                dp(RECOGNISE_WIDTH_DP), dp(48));
        btnParams.gravity = Gravity.TOP | Gravity.START;
        root.addView(btn, btnParams);

        // Debug companion to 支招: recognise the board only, without calling the engine, so the
        // raw reading (and any recognition problems) can be checked on the device.
        TextView recognise = new TextView(context);
        recognise.setText("识图");
        recognise.setTextColor(Color.WHITE);
        recognise.setTextSize(15f);
        recognise.setGravity(Gravity.CENTER);
        recognise.setTypeface(Typeface.DEFAULT_BOLD);
        recognise.setBackgroundResource(android.R.drawable.btn_default);
        recognise.setPadding(dp(12), dp(10), dp(12), dp(10));
        FrameLayout.LayoutParams radParams = new FrameLayout.LayoutParams(
                dp(RECOGNISE_WIDTH_DP), dp(48));
        radParams.gravity = Gravity.TOP | Gravity.START;
        radParams.leftMargin = dp(RECOGNISE_LEFT_DP);
        root.addView(recognise, radParams);

        // Saves the last recommendation (frame, board, engine output) when the player says the
        // move it gave was wrong. Nothing is recorded unless this is tapped.
        TextView wrong = new TextView(context);
        wrong.setText("记错");
        wrong.setTextColor(Color.WHITE);
        wrong.setTextSize(15f);
        wrong.setGravity(Gravity.CENTER);
        wrong.setTypeface(Typeface.DEFAULT_BOLD);
        wrong.setBackgroundResource(android.R.drawable.btn_default);
        wrong.setPadding(dp(12), dp(10), dp(12), dp(10));
        FrameLayout.LayoutParams wrongParams = new FrameLayout.LayoutParams(
                dp(RECOGNISE_WIDTH_DP), dp(48));
        wrongParams.gravity = Gravity.TOP | Gravity.START;
        wrongParams.leftMargin = dp(WRONG_LEFT_DP);
        root.addView(wrong, wrongParams);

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
                        if (hits(recognise, ev)) {
                            onRecogniseTapped.run();
                        } else if (hits(wrong, ev)) {
                            onWrongTapped.run();
                        } else {
                            onCaptureTapped.run();
                        }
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

    /**
     * Show a multi-line recognition/debug card. Used by the 识图 button to surface the raw
     * reading and any problems, which the one-line caption is too small for. There is no title
     * line; the state is carried by the text colour.
     */
    public void showDetail(String body, int textColor) {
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
            lp.bottomMargin = dp(BOTTOM_MARGIN_DP);
            layer.addView(makeDetailCard(body, textColor), lp);
            handler.removeCallbacks(dismissAdvice);
            handler.postDelayed(dismissAdvice, DETAIL_DISMISS_MS);
        });
    }

    private View makeDetailCard(String body, int textColor) {
        LinearLayoutBox box = new LinearLayoutBox(context);
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(14));
        background.setColor(0xF0121212);
        background.setStroke(dp(1), 0x40FFFFFF);
        box.setBackground(background);
        int pad = dp(18);
        box.setPadding(pad, dp(12), pad, dp(12));

        TextView detail = text(body, 13f, textColor, false);
        detail.setMaxWidth(dp(300));
        // The board grid only lines up when every cell has the same display width. The default
        // proportional face does not guarantee that for the space separators, so use a fixed
        // advance face; CJK glyphs fall back to the system CJK face at one em each.
        detail.setTypeface(Typeface.MONOSPACE);
        box.addView(detail);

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
        handler.removeCallbacks(dismissAdvice);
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

    /** Keep a saved x on screen, leaving at least the 支招 button partly tappable. */
    private int clampX(int x) {
        int screen = context.getResources().getDisplayMetrics().widthPixels;
        return Math.max(0, Math.min(x, screen - dp(48)));
    }

    private int clampY(int y) {
        int screen = context.getResources().getDisplayMetrics().heightPixels;
        return Math.max(0, Math.min(y, screen - dp(48)));
    }

    /** True when the touch landed inside the given view, in the root's coordinates. */
    private static boolean hits(View v, MotionEvent ev) {
        return ev.getX() >= v.getLeft() && ev.getX() <= v.getRight()
                && ev.getY() >= v.getTop() && ev.getY() <= v.getBottom();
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
