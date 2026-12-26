package com.happy.xiangqi.capture;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.ScaleXSpan;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.happy.xiangqi.core.Settings;
import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.ui.MainActivity;
import com.happy.xiangqi.engine.MoveAdvice;
import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRenderer;
import com.happy.xiangqi.vision.CellReading;

/**
 * Overlay windows: one small always-on-top bubble that both triggers a capture and reports the
 * recommended move. Tapping it runs the pipeline; double tapping shows the recognition marks;
 * dragging it moves it out of the way; long pressing it opens the app's main screen.
 *
 * <p>The advice is text only. It used to cover the screen with the capture and draw the move
 * onto the board, but the move is one line of Chinese notation — putting the game behind a
 * screenshot to show it was more obstruction than help, and the piece marks were the part
 * that needed checking, which the calibration screen already does properly.
 */
public class OverlayController {

    /** How long a recommendation (or an error) stays in the caption before reverting. */
    private static final long ADVICE_RESET_MS = 10_000L;
    /** Window in which a second tap counts as a double tap. */
    private static final long DOUBLE_TAP_MS = 320L;
    /** Hold without dragging this long to bring the app's main screen to the front. */
    private static final long LONG_PRESS_MS = 500L;

    private final Context context;
    private final CaptureCallback onCaptureTapped;
    private final WindowManager wm;
    private final Settings settings;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private View button;
    private TextView status;
    /** Full-screen transparent overlay that draws recognition marks; null until first shown. */
    private MarkView marks;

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
    private boolean longPressed;
    private long lastTapAt;
    /** Single tap waiting to see whether a second tap makes it a double tap. */
    private Runnable pendingTap;
    /** Fires when the bubble has been held still long enough to open the main screen. */
    private Runnable longPress;

    /** Capture request from the bubble; {@code showMarks} is true for a double tap. */
    public interface CaptureCallback {
        void onCaptureRequested(boolean showMarks);
    }

    public OverlayController(Context context, CaptureCallback onCaptureTapped) {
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
                    longPressed = false;
                    cancelLongPress();
                    longPress = () -> {
                        longPress = null;
                        longPressed = true;
                        if (pendingTap != null) {
                            handler.removeCallbacks(pendingTap);
                            pendingTap = null;
                        }
                        lastTapAt = 0L;
                        openMainActivity();
                    };
                    handler.postDelayed(longPress, LONG_PRESS_MS);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int dx = (int) (ev.getRawX() - downX);
                    int dy = (int) (ev.getRawY() - downY);
                    if (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4)) {
                        moved = true;
                        cancelLongPress();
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
                    cancelLongPress();
                    if (!moved && !longPressed) {
                        long now = SystemClock.uptimeMillis();
                        if (pendingTap != null && now - lastTapAt <= DOUBLE_TAP_MS) {
                            handler.removeCallbacks(pendingTap);
                            pendingTap = null;
                            lastTapAt = 0L;
                            // Double tap: capture and show the recognition marks.
                            onCaptureTapped.onCaptureRequested(true);
                        } else {
                            lastTapAt = now;
                            pendingTap = () -> {
                                pendingTap = null;
                                // Single tap: hide any marks, then capture normally.
                                clearMarks();
                                onCaptureTapped.onCaptureRequested(false);
                            };
                            handler.postDelayed(pendingTap, DOUBLE_TAP_MS);
                        }
                    } else if (moved) {
                        // Remember the spot so the button comes back where the user left it.
                        settings.setFloatingPosition(lp.x, lp.y);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    cancelLongPress();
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

    /**
     * Show the recognised pieces from a capture: a ring around every piece and a small glyph
     * badge just outside it, green when the piece type is settled and red when the winning
     * template is barely ahead of a rival. Double tap on the floating bubble shows the marks;
     * a single tap hides them. They sit outside the central disc the recogniser scores, so
     * even if a later frame contains them they cannot change the reading.
     */
    public void showMarks(BoardReading reading, int frameWidth, int frameHeight) {
        if (reading == null || frameWidth <= 0 || frameHeight <= 0) {
            return;
        }
        handler.post(() -> {
            ensureButton();
            ensureMarks();
            if (marks != null) {
                marks.setReading(reading, frameWidth, frameHeight);
                marks.setVisibility(View.VISIBLE);
            }
        });
    }

    /** Hide the recognition marks (single tap). */
    public void clearMarks() {
        handler.post(() -> {
            if (marks != null) {
                marks.clear();
                marks.setVisibility(View.GONE);
            }
        });
    }

    private void ensureMarks() {
        if (marks != null) {
            return;
        }
        MarkView view = new MarkView(context);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Match the captured frame, which includes the system bar areas.
            lp.setFitInsetsTypes(0);
            // Lay out over the whole display, including any display cutout. Otherwise the
            // window starts below the cutout and is shorter than the captured frame.
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        view.setVisibility(View.GONE);
        try {
            wm.addView(view, lp);
            marks = view;
        } catch (Exception ignored) {
        }
    }

    private void cancelLongPress() {
        if (longPress != null) {
            handler.removeCallbacks(longPress);
            longPress = null;
        }
    }

    /** Bring the app's own main screen to the front from the always-on-top bubble. */
    private void openMainActivity() {
        try {
            Intent i = new Intent(context, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            context.startActivity(i);
        } catch (Exception e) {
            Log.w("OverlayController", "could not open main screen", e);
        }
    }

    public void destroy() {
        handler.removeCallbacksAndMessages(null);
        pendingTap = null;
        longPress = null;
        if (button != null) {
            try {
                wm.removeView(button);
            } catch (Exception ignored) {
            }
        }
        if (marks != null) {
            try {
                wm.removeView(marks);
            } catch (Exception ignored) {
            }
        }
        button = null;
        status = null;
        marks = null;
    }

    private final class MarkView extends View {
        private static final int CONFIDENT = 0xFF00E676;
        private static final int WEAK = 0xFFFF5252;

        private BoardReading reading;
        private int frameWidth = 1;
        private int frameHeight = 1;

        MarkView(Context c) {
            super(c);
            setBackgroundColor(Color.TRANSPARENT);
        }

        void setReading(BoardReading r, int w, int h) {
            reading = r;
            frameWidth = Math.max(1, w);
            frameHeight = Math.max(1, h);
            invalidate();
        }

        void clear() {
            reading = null;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            BoardReading r = reading;
            if (r == null || getWidth() <= 0 || getHeight() <= 0) {
                return;
            }
            // Cells and geometry are in capture pixels, which cover the physical display. Map
            // them through display pixels first, then into this window's own coordinates: an
            // overlay window can be laid out below a status bar or cutout, so its top is not
            // screen y=0 and scaling the whole frame into the view's shorter height would
            // compress the marks downward instead of just offsetting them.
            int[] screen = displaySize();
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            float sx = screen[0] / (float) frameWidth;
            float sy = screen[1] / (float) frameHeight;
            canvas.save();
            canvas.translate(-loc[0], -loc[1]);
            canvas.scale(sx, sy);
            drawReading(canvas, r);
            canvas.restore();
        }

        private int[] displaySize() {
            WindowManager wm = (WindowManager) getContext().getSystemService(Context.WINDOW_SERVICE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Rect b = wm.getMaximumWindowMetrics().getBounds();
                return new int[]{b.width(), b.height()};
            }
            DisplayMetrics dm = new DisplayMetrics();
            @SuppressWarnings("deprecation")
            android.view.Display display = wm.getDefaultDisplay();
            display.getRealMetrics(dm);
            return new int[]{dm.widthPixels, dm.heightPixels};
        }

        private void drawReading(Canvas canvas, BoardReading r) {
            BoardGeometry g = r.geometry;
            float radius = (float) (Math.min(g.stepX, g.stepY) * 0.44);
            if (radius <= 0f) {
                return;
            }

            Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Math.max(2f, radius * 0.08f));

            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setStyle(Paint.Style.FILL);
            bg.setColor(0xD0181818);

            Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
            label.setTypeface(Typeface.DEFAULT_BOLD);
            label.setTextAlign(Paint.Align.CENTER);
            label.setTextSize(radius * 0.55f);
            Paint.FontMetrics fm = label.getFontMetrics();
            float textCenterOffset = -(fm.ascent + fm.descent) / 2f;

            for (CellReading cell : r.cells) {
                if (cell.code == null) {
                    continue;
                }
                boolean confident = cell.margin >= BoardRenderer.CONFIDENT;
                int color = confident ? CONFIDENT : WEAK;
                ring.setColor(color);
                if (!confident) {
                    ring.setStrokeWidth(Math.max(3f, radius * 0.13f));
                } else {
                    ring.setStrokeWidth(Math.max(2f, radius * 0.08f));
                }
                canvas.drawCircle(cell.centreX, cell.centreY, radius, ring);

                // The badge is deliberately offset outside the central disc so this overlay
                // never hides the strokes the recogniser correlates against.
                String glyph = BoardRenderer.glyph(cell.code);
                label.setColor(color);
                float lx = cell.centreX + (float) (g.stepX * 0.40);
                float ly = cell.centreY - (float) (g.stepY * 0.40);
                float halfW = label.measureText(glyph) / 2f + label.getTextSize() * 0.20f;
                float halfH = label.getTextSize() * 0.58f;
                RectF box = new RectF(lx - halfW, ly - halfH, lx + halfW, ly + halfH);
                float corner = label.getTextSize() * 0.22f;
                canvas.drawRoundRect(box, corner, corner, bg);
                canvas.drawText(glyph, lx, ly + textCenterOffset, label);
            }
        }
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
