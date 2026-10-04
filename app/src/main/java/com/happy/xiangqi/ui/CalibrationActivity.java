package com.happy.xiangqi.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.happy.xiangqi.capture.BmpMat;
import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.engine.MoveAdvice;
import com.happy.xiangqi.engine.PikafishEngine;
import com.happy.xiangqi.vision.AndroidTemplateSource;
import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRenderer;
import com.happy.xiangqi.vision.BoardRecogniser;
import com.happy.xiangqi.vision.BoardValidator;

import org.opencv.core.Mat;

import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

/**
 * Calibration and diagnostics.
 *
 * <p>Loads a screenshot of the start position, draws what the recogniser read, and lets the
 * board position be nudged if this device's layout differs from the built-in fractions. This
 * is the quickest way to confirm the vision pipeline is working before relying on it in game.
 */
public class CalibrationActivity extends AppCompatActivity {

    private ImageView image;
    private TextView status;
    private TextView details;
    private SeekBar offsetXBar;
    private SeekBar offsetYBar;
    private SeekBar scaleBar;
    private TextView offsetXLabel;
    private TextView offsetYLabel;
    private TextView scaleLabel;

    private Bitmap bitmap;
    private Bitmap preview;
    private BoardReading reading;

    /** Absolute calibration nudges, in pixels of the loaded screenshot. */
    private int offsetX = 0;
    private int offsetY = 0;
    private int scalePercent = 100;

    /** Recognition is expensive, so reuse one instance instead of reloading templates. */
    private BoardRecogniser recogniser;
    private volatile boolean running = false;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF141414);

        root.addView(button("1. 选择开局截图", () -> pickImage()));

        image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackgroundColor(0xFF202020);
        LinearLayout.LayoutParams imageParams = new LinearLayout.LayoutParams(-1, 0, 1f);
        imageParams.setMargins(0, dp(8), 0, dp(8));
        root.addView(image, imageParams);

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(14f);
        root.addView(status);
        details = new TextView(this);
        details.setTextColor(0xFF9E9E9E);
        details.setTextSize(11f);
        details.setTypeface(Typeface.MONOSPACE);
        root.addView(details);

        // Calibration controls, in a scroll view so they do not crowd the picture.
        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.VERTICAL);
        offsetXBar = addSlider(ctl, "水平偏移", -60, 60, v -> {
            offsetX = v;
            offsetXLabel.setText("水平偏移 " + v + " px");
            rerun();
        });
        offsetXLabel = (TextView) ctl.getChildAt(0);
        offsetYBar = addSlider(ctl, "垂直偏移", -60, 60, v -> {
            offsetY = v;
            offsetYLabel.setText("垂直偏移 " + v + " px");
            rerun();
        });
        offsetYLabel = (TextView) ctl.getChildAt(2);
        scaleBar = addSlider(ctl, "棋盘缩放", 88, 118, v -> {
            scalePercent = v;
            scaleLabel.setText("棋盘缩放 " + v + " %");
            rerun();
        });
        scaleLabel = (TextView) ctl.getChildAt(4);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.addView(button("保存校准值", 1f, () -> saveCalibration()));
        actions.addView(button("恢复默认", 1f, () -> {
            Advisor.getSettings().setCustomGeometry(null);
            offsetX = 0;
            offsetY = 0;
            scalePercent = 100;
            offsetXBar.setProgress(60);
            offsetYBar.setProgress(60);
            scaleBar.setProgress(12);
            offsetXLabel.setText("水平偏移 0 px");
            offsetYLabel.setText("垂直偏移 0 px");
            scaleLabel.setText("棋盘缩放 100 %");
            rerun();
        }));
        ctl.addView(actions);
        ctl.addView(button("2. 用引擎试算这局", 0f, true, () -> analyse()));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(ctl);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, dp(210)));
        setContentView(root);
    }

    /**
     * Adds a labelled slider. The callback fires only when the user lets go, so dragging
     * does not trigger a full re-recognition per pixel.
     */
    private SeekBar addSlider(LinearLayout parent, String label, int min, int max,
                              IntConsumer onCommit) {
        TextView text = new TextView(this);
        text.setTextColor(Color.WHITE);
        text.setTextSize(12f);
        text.setText(label + " 0");
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(-min);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                int v = p + min;
                text.setText(label + " " + v);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                onCommit.accept(bar.getProgress() + min);
            }
        });
        parent.addView(text);
        parent.addView(bar);
        return bar;
    }

    private Button button(String text, Runnable onClick) {
        return button(text, 0f, false, onClick);
    }

    private Button button(String text, float weight, Runnable onClick) {
        return button(text, weight, false, onClick);
    }

    private Button button(String text, float weight, boolean margin, Runnable onClick) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setOnClickListener(v -> onClick.run());
        if (weight > 0f) {
            b.setLayoutParams(new LinearLayout.LayoutParams(0, -2, weight));
        } else if (margin) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            b.setLayoutParams(lp);
        }
        return b;
    }

    private final ActivityResultLauncher<String> pickLauncher = registerForActivityResult(
            new ActivityResultContracts.GetContent(),
            uri -> {
                if (uri != null) {
                    load(uri);
                }
            });

    private void pickImage() {
        pickLauncher.launch("image/*");
    }

    private void load(Uri uri) {
        Bitmap bmp = null;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in != null) {
                bmp = BitmapFactory.decodeStream(in);
            }
        } catch (Exception ignored) {
        }
        if (bmp == null) {
            toast("无法读取图片");
            return;
        }
        bitmap = bmp;
        preview = null;
        offsetX = 0;
        offsetY = 0;
        scalePercent = 100;
        offsetXBar.setProgress(60);
        offsetYBar.setProgress(60);
        scaleBar.setProgress(12);
        rerun();
    }

    /** Predicted geometry for the current calibration nudges. */
    private BoardGeometry tunedGeometry(Bitmap bmp) {
        BoardGeometry base = Advisor.getSettings().geometry();
        double s = scalePercent / 100.0;
        double cx = bmp.getWidth() / 2.0;
        double cy = bmp.getHeight() / 2.0;
        double ox = base.originX * bmp.getWidth() * s + offsetX;
        double oy = base.originY * bmp.getHeight() * s + offsetY;
        return new BoardGeometry(
                ox + cx * (1 - s),
                oy + cy * (1 - s),
                base.stepX * bmp.getWidth() * s,
                base.stepY * bmp.getHeight() * s
        );
    }

    private void rerun() {
        final Bitmap bmp = bitmap;
        if (bmp == null) {
            return;
        }
        if (running) {
            return;
        }
        running = true;
        status.setText("识别中…");
        BoardRecogniser rec = recogniser;
        if (rec == null) {
            rec = new BoardRecogniser(new AndroidTemplateSource(this));
            recogniser = rec;
        }
        final BoardRecogniser recogniserRef = rec;
        final BoardGeometry geometry = tunedGeometry(bmp);
        executor.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                BoardReading result;
                Mat mat = BmpMat.toMat(bmp);
                try {
                    result = BoardValidator.oriented(recogniserRef.recognise(
                            mat, true, geometry, !Advisor.getSettings().isRedAtBottom()));
                } finally {
                    mat.release();
                }
                long ms = System.currentTimeMillis() - t0;
                reading = result;
                Bitmap annotated = BoardRenderer.annotate(bmp, result);
                runOnUiThread(() -> {
                    if (preview != null) {
                        preview.recycle();
                    }
                    preview = annotated;
                    image.setImageBitmap(annotated);
                    report(result, ms);
                });
            } catch (Throwable t) {
                String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                runOnUiThread(() -> {
                    status.setTextColor(0xFFE57373);
                    status.setText("识别失败：" + message);
                });
            } finally {
                running = false;
            }
        });
    }

    private void report(BoardReading r, long ms) {
        List<String> problems = new java.util.ArrayList<>(BoardValidator.validate(r));
        float lowest = 0f;
        boolean first = true;
        for (com.happy.xiangqi.vision.CellReading cell : r.cells) {
            if (cell.score > 0 && (first || cell.score < lowest)) {
                lowest = cell.score;
                first = false;
            }
        }
        boolean ok = problems.isEmpty();
        status.setTextColor(ok ? 0xFF81C784 : 0xFFE57373);
        StringBuilder sb = new StringBuilder();
        sb.append(ok ? "✓ 识别正确" : "✗ 有问题");
        sb.append("   棋子 ").append(r.getPieceCount()).append("/32");
        sb.append("   最低置信 ").append(String.format("%.2f", lowest));
        sb.append("   ").append(ms).append(" ms");
        if (!problems.isEmpty()) {
            sb.append('\n').append(join(problems, "；"));
        }
        status.setText(sb.toString());
        details.setText("FEN " + r.toFen());
    }

    private static String join(List<String> parts, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append(sep);
            }
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private void saveCalibration() {
        BoardGeometry g = reading != null ? reading.geometry : null;
        Bitmap bmp = bitmap;
        if (g == null || bmp == null) {
            toast("先选择截图并确认识别正确");
            return;
        }
        Advisor.getSettings().setCustomGeometry(new BoardGeometry(
                g.originX / bmp.getWidth(),
                g.originY / bmp.getHeight(),
                g.stepX / bmp.getWidth(),
                g.stepY / bmp.getHeight()
        ));
        toast("已保存校准值，实战中将使用该布局");
    }

    private void analyse() {
        BoardReading r = reading;
        if (r == null) {
            toast("先选择一张截图");
            return;
        }
        if (!hasCode(r, "r_jiang") || !hasCode(r, "b_jiang")) {
            toast("未识别到双方将帅，请先调整校准");
            return;
        }
        String fen = r.toFen();
        details.setText("引擎分析中…");
        executor.execute(() -> {
            String text;
            PikafishEngine eng = null;
            try {
                eng = new PikafishEngine(this);
                eng.start();
                Analysis a = eng.analyse(fen, Advisor.getSettings().getThinkTimeMs());
                MoveAdvice best = a.best;
                StringBuilder sb = new StringBuilder();
                sb.append("引擎 ").append(a.engineName).append('\n');
                sb.append("FEN  ").append(fen).append('\n');
                sb.append("推荐 ").append(best != null ? best.chinese : "—");
                sb.append("   评分 ").append(best != null ? best.scoreText() : "—");
                sb.append("   深度 ").append(a.depth);
                sb.append("   ").append(a.nodes).append(" 节点");
                sb.append("   ").append(a.elapsedMs).append("ms\n");
                if (!a.alternatives.isEmpty()) {
                    int count = Math.min(3, a.alternatives.size());
                    sb.append("备选 ");
                    for (int i = 0; i < count; i++) {
                        if (i > 0) {
                            sb.append("   ");
                        }
                        MoveAdvice alt = a.alternatives.get(i);
                        sb.append(alt.chinese).append("(").append(alt.scoreText()).append(")");
                    }
                }
                text = sb.toString();
            } catch (Throwable t) {
                String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                text = "引擎不可用：" + message + "\n\n" +
                        "若为“引擎文件缺失/不可执行”，说明该机型没有对应的 libpikafish.so。";
            } finally {
                if (eng != null) {
                    try {
                        eng.close();
                    } catch (Exception ignored) {
                    }
                }
            }
            final String out = text;
            runOnUiThread(() -> details.setText(out));
        });
    }

    private static boolean hasCode(BoardReading r, String code) {
        for (com.happy.xiangqi.vision.CellReading cell : r.cells) {
            if (code.equals(cell.code)) {
                return true;
            }
        }
        return false;
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        if (preview != null) {
            preview.recycle();
        }
        preview = null;
        super.onDestroy();
    }
}
