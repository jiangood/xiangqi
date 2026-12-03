package com.happy.xiangqi.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.happy.xiangqi.core.Diagnostics;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The record list: one row per completed {@code 支招}, newest first. Every record is written
 * automatically by the capture pipeline and the share/pick screen, so this screen is just a
 * viewer — tap a row for the framed capture and the full report, long-press to delete one, or
 * use 清空 to empty the folder.
 */
public class RecordsActivity extends AppCompatActivity {

    private TextView count;
    private LinearLayout list;

    private final ExecutorService io = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF141414);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("记录");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(24f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        Button clear = new Button(this);
        clear.setText("清空");
        clear.setOnClickListener(v -> confirmClear());
        header.addView(clear, new LinearLayout.LayoutParams(-2, -2));
        root.addView(header);

        count = new TextView(this);
        count.setTextColor(0xFF9E9E9E);
        count.setTextSize(13f);
        count.setPadding(0, dp(4), 0, dp(8));
        root.addView(count);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list, new ViewGroup.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);
    }

    private void reload() {
        io.execute(() -> {
            final List<Diagnostics.Record> records = Diagnostics.records(this);
            runOnUiThread(() -> render(records));
        });
    }

    private void render(List<Diagnostics.Record> records) {
        count.setText("共 " + records.size() + " 条（最近 40 条）");
        list.removeAllViews();
        if (records.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("还没有记录。点一次悬浮窗的「支招」，或分析一张截图，就会自动记下来。");
            empty.setTextColor(0xFF9E9E9E);
            empty.setTextSize(13f);
            list.addView(empty);
            return;
        }
        for (Diagnostics.Record r : records) {
            list.addView(row(r));
        }
    }

    private View row(Diagnostics.Record r) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setBackgroundColor(0xFF1E1E1E);
        ll.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        ll.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText(r.move);
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        ll.addView(title);

        TextView sub = new TextView(this);
        sub.setText(entryLabel(r.where) + "  ·  " + orUnknown(r.time));
        sub.setTextColor(0xFF9E9E9E);
        sub.setTextSize(12f);
        ll.addView(sub);

        ll.setOnClickListener(v -> showDetail(r));
        ll.setOnLongClickListener(v -> {
            confirmDelete(r);
            return true;
        });
        return ll;
    }

    private void showDetail(Diagnostics.Record r) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(0xFF141414);
        content.setPadding(dp(16), dp(12), dp(16), dp(12));

        TextView title = new TextView(this);
        title.setText(entryLabel(r.where) + "  " + orUnknown(r.time)
                + (r.timings == null ? "" : "\n耗时  " + r.timings.replace(" | ", "  ·  "))
                + sourceLine(r)
                + (r.fen == null ? "" : "\n" + r.fen));
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(14f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(title);

        if (r.image != null && r.image.exists()) {
            Bitmap bmp = decode(r.image);
            if (bmp != null) {
                ImageView image = new ImageView(this);
                image.setAdjustViewBounds(true);
                image.setImageBitmap(bmp);
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-1, -2);
                ip.topMargin = dp(8);
                content.addView(image, ip);
            }
        }

        TextView body = new TextView(this);
        body.setText(r.body);
        body.setTextColor(0xFFBDBDBD);
        body.setTextSize(11f);
        body.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = dp(8);
        content.addView(body, bp);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content, new ViewGroup.LayoutParams(-1, -2));

        new AlertDialog.Builder(this)
                .setTitle("记录详情")
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .setNeutralButton("删除", (d, w) -> confirmDelete(r))
                .show();
    }

    private void confirmDelete(Diagnostics.Record r) {
        new AlertDialog.Builder(this)
                .setTitle("删除这条记录？")
                .setMessage(orUnknown(r.time) + "\n" + r.move)
                .setPositiveButton("删除", (d, w) -> io.execute(() -> {
                    Diagnostics.delete(r);
                    reload();
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空全部记录？")
                .setMessage("将删除所有已保存的截图与报告，无法恢复。")
                .setPositiveButton("清空", (d, w) -> io.execute(() -> {
                    Diagnostics.clear(this);
                    reload();
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    /** Decode a capture, downsampled so a full-screen frame cannot blow the heap. */
    private Bitmap decode(File file) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        int sample = 1;
        while (bounds.outWidth / sample > 1080) {
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        try {
            return BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        } catch (Exception e) {
            return null;
        }
    }

    private static String entryLabel(String where) {
        if ("overlay".equals(where)) {
            return "悬浮支招";
        }
        if ("shot".equals(where)) {
            return "截图分析";
        }
        return where == null ? "记录" : where;
    }

    /** Which engine answered, plus the server round trip when there was one; "" for old records. */
    private static String sourceLine(Diagnostics.Record r) {
        if (r.source == null || r.source.isEmpty()) {
            return "";
        }
        String line = "\n来源  " + r.source;
        if (r.serverRoundTripMs > 0) {
            line += "（往返 " + r.serverRoundTripMs + " ms）";
        }
        return line;
    }

    private static String orUnknown(String s) {
        return s == null || s.isEmpty() ? "(未知时间)" : s;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
