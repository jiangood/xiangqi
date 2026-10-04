package com.happy.xiangqi.vision;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads the piece templates out of the APK's assets. */
public class AndroidTemplateSource implements TemplateSource {

    public static final String DIR = "templates";
    public static final String MANIFEST = DIR + "/templates.json";

    private final Context context;

    public AndroidTemplateSource(Context context) {
        this.context = context;
    }

    @Override
    public Map<String, List<String>> manifest() {
        String json;
        try (InputStream in = context.getAssets().open(MANIFEST)) {
            json = readAll(in);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        try {
            JSONObject root = new JSONObject(json);
            JSONObject codes = root.getJSONObject("codes");
            Map<String, List<String>> out = new LinkedHashMap<>();
            Iterator<String> keys = codes.keys();
            while (keys.hasNext()) {
                String code = keys.next();
                org.json.JSONArray names = codes.getJSONArray(code);
                List<String> list = new ArrayList<>();
                for (int i = 0; i < names.length(); i++) {
                    list.add(names.getString(i));
                }
                out.put(code, list);
            }
            return out;
        } catch (org.json.JSONException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public byte[] read(String name) {
        try (InputStream in = context.getAssets().open(DIR + "/" + name + ".png")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(in, out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void copy(InputStream in, ByteArrayOutputStream out) throws IOException {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        copy(in, out);
        return out.toString("UTF-8");
    }
}
