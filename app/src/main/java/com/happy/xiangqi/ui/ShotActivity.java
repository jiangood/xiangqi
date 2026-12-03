package com.happy.xiangqi.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.exifinterface.media.ExifInterface;

import com.happy.xiangqi.capture.BmpMat;
import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.core.Diagnostics;
import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.engine.EngineRouter;
import com.happy.xiangqi.engine.MoveAdvice;
import com.happy.xiangqi.engine.PikafishEngine;
import com.happy.xiangqi.vision.AndroidTemplateSource;
import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRenderer;
import com.happy.xiangqi.vision.BoardRecogniser;
import com.happy.xiangqi.vision.BoardValidator;
import com.happy.xiangqi.vision.Recognition;

import org.opencv.core.Mat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Analyses a screenshot picked from the gallery on the main screen.
 *
 * <p>This is the path to use when the floating button is not wanted: pick a screenshot of the
 * position and get the recommendation on a full screen, with the board drawn back at you so
 * the reading can be checked. It is internal to the app and is not registered for the system
 * share sheet.
 */
public class ShotActivity extends AppCompatActivity {

    private static final String TAG = "ShotActivity";

    private ImageView image;
    private TextView status;
    private TextView advice;
    private TextView progress;

    private Bitmap source;
    private BoardReading reading;
    private Analysis analysis;
    private BoardRecogniser recogniser;
    private PikafishEngine engine;
    private final Object engineLock = new Object();
    private volatile boolean busy = false;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();

        Uri uri = getIntent().getData();
        if (uri == null) {
            status.setText("没有收到图片");
            return;
        }
        Diagnostics.Timings timings = new Diagnostics.Timings();
        Bitmap bmp = null;
        try {
            bmp = load(uri);
        } catch (Exception ignored) {
            Log.w(TAG, "cannot read " + uri, ignored);
        }
        if (bmp == null) {
            status.setText("无法读取图片");
            return;
        }
        source = bmp;
        image.setImageBitmap(bmp);
        // Starting the engine (a child process plus the network load) takes most of a second.
        // Begin it now so it runs beside the recognition instead of after it.
        Thread warm = new Thread(this::startEngineQuietly, "xiangqi-engine-start");
        warm.setDaemon(true);
        warm.start();
        timings.mark("读图");
        run(timings);
    }

    private Bitmap load(Uri uri) throws IOException {
        byte[] bytes;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IOException("empty stream");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            bytes = out.toByteArray();
        }
        Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (bmp == null) {
            throw new IOException("not an image");
        }
        // Gallery images can carry a rotation tag; screenshots normally do not, but a
        // sideways board would look like a recognition failure.
        float degrees = 0f;
        try (InputStream stream = getContentResolver().openInputStream(uri)) {
            if (stream != null) {
                int orientation = new ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                if (orientation == ExifInterface.ORIENTATION_ROTATE_90) {
                    degrees = 90f;
                } else if (orientation == ExifInterface.ORIENTATION_ROTATE_180) {
                    degrees = 180f;
                } else if (orientation == ExifInterface.ORIENTATION_ROTATE_270) {
                    degrees = 270f;
                }
            }
        } catch (Exception ignored) {
        }
        if (degrees != 0f) {
            Matrix matrix = new Matrix();
            matrix.postRotate(degrees);
            Bitmap rotated = Bitmap.createBitmap(
                    bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), matrix, true);
            if (rotated != bmp) {
                bmp.recycle();
            }
            bmp = rotated;
        }
        return bmp;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF141414);
        root.setPadding(dp(12), dp(12), dp(12), dp(12));

        status = new TextView(this);
        status.setTextColor(0xFF9E9E9E);
        status.setTextSize(13f);
        root.addView(status);

        image = new ImageView(this);
        image.setAdjustViewBounds(true);
        root.addView(image, new LinearLayout.LayoutParams(-1, 0, 1f));

        progress = new TextView(this);
        progress.setTextColor(0xFF9E9E9E);
        progress.setTextSize(12f);
        progress.setVisibility(View.GONE);
        root.addView(progress);

        TextView adviceView = new TextView(this);
        adviceView.setTextColor(0xFFFFFFFF);
        adviceView.setTextSize(16f);
        advice = adviceView;
        ScrollView adviceScroll = new ScrollView(this);
        adviceScroll.addView(adviceView);
        root.addView(adviceScroll, new LinearLayout.LayoutParams(-1, dp(120)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button pickButton = new Button(this);
        pickButton.setText("换一张");
        row.addView(pickButton, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(row);

        setContentView(root);

        pickButton.setOnClickListener(v -> pickLauncher.launch("image/*"));
    }

    private final ActivityResultLauncher<String> pickLauncher = registerForActivityResult(
            new ActivityResultContracts.GetContent(),
            uri -> {
                if (uri == null) {
                    return;
                }
                Diagnostics.Timings timings = new Diagnostics.Timings();
                Bitmap bmp = null;
                try {
                    bmp = load(uri);
                } catch (Exception ignored) {
                }
                if (bmp == null) {
                    toast("无法读取图片");
                    return;
                }
                if (source != null) {
                    source.recycle();
                }
                source = bmp;
                image.setImageBitmap(bmp);
                timings.mark("读图");
                run(timings);
            });

    /** Recognise, validate, then search. Re-entrant: a run still in flight is left to finish. */
    private void run(Diagnostics.Timings timings) {
        final Bitmap bmp = source;
        if (bmp == null) {
            return;
        }
        if (busy) {
            return;
        }
        busy = true;
        runOnUiThread(() -> {
            status.setText("识别中…");
            progress.setVisibility(View.VISIBLE);
        });
        executor.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                BoardRecogniser rec = recogniser;
                if (rec == null) {
                    rec = new BoardRecogniser(new AndroidTemplateSource(this));
                    recogniser = rec;
                }
                BoardGeometry geometry = Advisor.getSettings().geometry();

                BoardReading read;
                Mat mat = BmpMat.toMat(bmp);
                try {
                    read = Recognition.readForPlayer(rec, mat, geometry);
                } finally {
                    mat.release();
                }
                timings.mark("识别");

                List<String> problems = BoardValidator.validate(read);
                timings.mark("校验");
                if (!problems.isEmpty()) {
                    show(read, null, join(problems, "；"), null,
                            System.currentTimeMillis() - t0);
                    return;
                }

                // The engine was started in onCreate; this only waits if it is still coming up.
                // The server is opt-in: null means it is not selected, while a failure of a
                // selected server stops the analysis instead of quietly using the local engine.
                int depth = Advisor.getSettings().getSearchDepth();
                String fen = read.toFen();
                Analysis result;
                List<String> transcript = Collections.emptyList();
                try {
                    result = EngineRouter.tryServer(fen, depth, 1);
                } catch (RuntimeException e) {
                    timings.mark("引擎");
                    show(read, null, null,
                            e.getMessage() != null ? e.getMessage() : "服务端分析失败",
                            System.currentTimeMillis() - t0);
                    return;
                }
                if (result == null) {
                    ensureEngineStarted();
                    PikafishEngine eng = engine;
                    result = eng.analyseDepth(fen, depth, 1);
                    transcript = new ArrayList<>(eng.lastExchange());
                }
                timings.mark("引擎");
                analysis = result;
                Advisor.publishReading(read);
                Advisor.publishAnalysis(result);
                long elapsed = System.currentTimeMillis() - t0;
                show(read, result, null, null, elapsed);
                timings.mark("绘制");
                // Archive the recommendation automatically; the record list on the main screen is
                // where it is reviewed, so there is no manual save button. It goes after the
                // result because PNG-compressing a full frame takes ~0.8 s.
                try {
                    Diagnostics.record(this, "shot", "auto", read, result,
                            transcript, bmp, timings);
                } catch (Throwable archiveFailure) {
                    // A failed diagnostic copy must not replace an answer that is already shown.
                    Log.w(TAG, "cannot archive the recommendation", archiveFailure);
                }
            } catch (Throwable t) {
                // Recognition and the engine both run off the UI thread, and a failure there
                // used to take the whole process down with it, which reads as the app simply
                // quitting on a screenshot. Report it on the page instead.
                String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                runOnUiThread(() -> {
                    status.setText("分析失败");
                    progress.setVisibility(View.GONE);
                    advice.setText("分析失败：" + message);
                });
            } finally {
                busy = false;
            }
        });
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

    /** Start the engine once, from the background warm-up or from the analysis thread. */
    private void ensureEngineStarted() {
        synchronized (engineLock) {
            if (engine == null) {
                engine = new PikafishEngine(this);
            }
            // start() launches a child process; calling it on an already-started engine would
            // leak the previous one, so only start when needed.
            if (!engine.isReady()) {
                engine.start(PikafishEngine.resolveThreads(
                        Advisor.getSettings().getEngineThreads()));
            }
        }
    }

    private void startEngineQuietly() {
        if (Advisor.getSettings().isServerUsable()) {
            // Remote-only mode; ensureEngineStarted() still runs if the user turns the server off.
            return;
        }
        try {
            ensureEngineStarted();
        } catch (Throwable t) {
            Log.w(TAG, "engine failed to start", t);
        }
    }

    private void show(BoardReading read, Analysis analysis, String problems,
                      String error, long ms) {
        reading = read;
        MoveAdvice best = analysis != null ? analysis.best : null;
        Bitmap src = source;
        Bitmap annotated = null;
        try {
            // Only the recognition overlay is drawn: the recommended move is reported as text,
            // so the board stays readable instead of being covered by start/target marks.
            if (src != null) {
                annotated = BoardRenderer.annotate(src, read);
            }
        } catch (Exception ignored) {
        }
        final Bitmap toShow = annotated != null ? annotated : src;

        StringBuilder st = new StringBuilder();
        st.append("棋子 ").append(read.getPieceCount());
        st.append("   置信 ").append(String.format("%.2f", read.confidence));
        st.append("   ").append(ms).append(" ms");
        final String statusText = st.toString();

        final String adviceText;
        if (problems != null) {
            adviceText = "识别可能有问题，已停止分析：\n" + problems;
        } else if (error != null) {
            adviceText = "分析已停止：\n" + error
                    + "\n想改用本机引擎，请在设置里关闭「服务端引擎优先」。";
        } else if (analysis == null || best == null) {
            adviceText = "引擎没有给出走法";
        } else {
            StringBuilder ab = new StringBuilder();
            ab.append("推荐  ").append(best.chinese).append('\n');
            ab.append("评分  ").append(best.scoreText());
            ab.append("    深度 ").append(analysis.depth);
            ab.append("    ").append(analysis.elapsedMs).append("ms\n");
            ab.append("引擎  ").append(analysis.engineName).append('\n');
            adviceText = ab.toString();
        }

        runOnUiThread(() -> {
            image.setImageBitmap(toShow);
            status.setText(statusText);
            progress.setVisibility(View.GONE);
            advice.setText(adviceText);
        });
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        // Serialise with the background starter: closing an engine it is still bringing up
        // would either leak the process or hand a closed one to the next run.
        synchronized (engineLock) {
            if (engine != null) {
                try {
                    engine.close();
                } catch (Exception ignored) {
                }
            }
            engine = null;
        }
        if (source != null) {
            source.recycle();
        }
        source = null;
        super.onDestroy();
    }

    /** Explicit, in-app intent carrying the picked image as its data URI. */
    public static Intent intentFor(Context context, Uri uri) {
        Intent intent = new Intent(context, ShotActivity.class);
        intent.setData(uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return intent;
    }
}
