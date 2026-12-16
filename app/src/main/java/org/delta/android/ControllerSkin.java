package org.delta.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class ControllerSkin {
    private static final long MAX_ART = 20L * 1024 * 1024;
    static final long MAX_SKIN = 32L * 1024 * 1024;
    private static final int MAX_BITMAP_EDGE = 1800;

    record Button(RectF frame, String[] inputs, boolean directional, boolean analog, boolean touch) {}
    record Screen(RectF source, RectF target) {}
    record Layout(Bitmap artwork, float aspect, boolean translucent, ArrayList<Button> buttons,
                  ArrayList<Screen> screens) {}
    record Description(Console console, String name) {}

    static Description describe(File file) throws Exception {
        try (ZipFile zip = new ZipFile(file)) {
            JSONObject info = readInfo(zip);
            String id = info.getString("gameTypeIdentifier").toLowerCase(Locale.ROOT);
            String system = id.substring(id.lastIndexOf('.') + 1);
            if ("gen".equals(system)) system = "genesis";
            Console console;
            try {
                console = Console.valueOf(system.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException invalid) {
                throw new IOException("The skin is for an unsupported system.");
            }
            if (console == Console.N3DS) throw new IOException("3DS games use the built-in skins.");
            if (select(info, false, false) == null && select(info, true, false) == null
                    && select(info, false, true) == null && select(info, true, true) == null) {
                throw new IOException("The skin does not have a supported phone or tablet layout.");
            }
            return new Description(console, info.getString("name"));
        }
    }

    static Layout read(Context context, File file, boolean wide, boolean tablet) throws Exception {
        try (ZipFile zip = new ZipFile(file)) {
            JSONObject definition = select(readInfo(zip), wide, tablet);
            if (definition == null) return null;
            JSONObject size = definition.getJSONObject("mappingSize");
            float width = (float) size.getDouble("width");
            float height = (float) size.getDouble("height");
            if (!(width >= 1 && width <= 20000 && height >= 1 && height <= 20000)) return null;
            JSONObject asset = definition.optJSONObject("assets");
            String name = "";
            if (asset != null) {
                for (String key : new String[]{"resizable", "large", "medium", "small"}) {
                    name = asset.optString(key);
                    if (!name.isEmpty()) break;
                }
            }
            Bitmap artwork = name.isEmpty() ? null : artwork(context, zip, name);
            ArrayList<Button> buttons = new ArrayList<>();
            JSONArray items = definition.optJSONArray("items");
            JSONObject extended = definition.optJSONObject("extendedEdges");
            for (int i = 0; items != null && i < Math.min(items.length(), 128); ++i) {
                JSONObject item = items.optJSONObject(i);
                if (item == null || "app".equals(item.optString("placement"))) continue;
                JSONObject box = item.optJSONObject("frame");
                if (box == null) continue;
                RectF frame = rect(box, width, height);
                JSONObject edges = item.optJSONObject("extendedEdges");
                frame.left -= edge(edges, extended, "left") / width;
                frame.right += edge(edges, extended, "right") / width;
                frame.top -= edge(edges, extended, "top") / height;
                frame.bottom += edge(edges, extended, "bottom") / height;
                JSONArray flat = item.optJSONArray("inputs");
                if (flat != null) {
                    String[] inputs = new String[Math.min(16, flat.length())];
                    for (int j = 0; j < inputs.length; j++) inputs[j] = flat.optString(j).toLowerCase(Locale.ROOT);
                    buttons.add(new Button(frame, inputs, false, false, false));
                } else {
                    JSONObject mapped = item.optJSONObject("inputs");
                    if (mapped == null) continue;
                    if (mapped.has("up")) {
                        String[] directions = {"up", "down", "left", "right"};
                        for (int j = 0; j < directions.length; j++) {
                            directions[j] = mapped.optString(directions[j]).toLowerCase(Locale.ROOT);
                        }
                        buttons.add(new Button(frame, directions, true, item.has("thumbstick"), false));
                    } else if (mapped.has("x") && mapped.has("y")) {
                        buttons.add(new Button(frame, new String[0], false, false, true));
                    }
                }
            }
            ArrayList<Screen> screens = new ArrayList<>();
            JSONObject single = definition.optJSONObject("gameScreenFrame");
            if (single != null) screens.add(new Screen(null, rect(single, width, height)));
            JSONArray list = definition.optJSONArray("screens");
            for (int i = 0; single == null && list != null && i < Math.min(2, list.length()); ++i) {
                JSONObject screen = list.optJSONObject(i);
                if (screen == null || "app".equals(screen.optString("placement"))) continue;
                JSONObject output = screen.optJSONObject("outputFrame");
                if (output == null) continue;
                JSONObject source = screen.optJSONObject("inputFrame");
                screens.add(new Screen(source == null ? null : rect(source, 1, 1), rect(output, width, height)));
            }
            if (buttons.isEmpty() || artwork == null) return null;
            return new Layout(artwork, width / height, definition.optBoolean("translucent"), buttons, screens);
        }
    }

    private static JSONObject readInfo(ZipFile zip) throws Exception {
        ZipEntry entry = zip.getEntry("info.json");
        if (entry == null || zip.size() > 128) throw new IOException("Invalid skin archive.");
        try (InputStream input = zip.getInputStream(entry); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            GameStore.transfer(input, bytes, 512 * 1024);
            return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    private static JSONObject select(JSONObject info, boolean wide, boolean tablet) {
        JSONObject all = info.optJSONObject("representations");
        if (all == null) return null;
        String orientation = wide ? "landscape" : "portrait";
        String[] devices = tablet ? new String[]{"ipad", "iphone"} : new String[]{"iphone", "ipad"};
        for (String device : devices) {
            JSONObject layouts = all.optJSONObject(device);
            if (layouts == null) continue;
            for (String kind : new String[]{"edgeToEdge", "standard"}) {
                JSONObject category = layouts.optJSONObject(kind);
                JSONObject found = category == null ? null : category.optJSONObject(orientation);
                if (found != null) return found;
            }
            JSONObject legacy = layouts.optJSONObject(orientation);
            if (legacy != null) return legacy;
        }
        return null;
    }

    private static float edge(JSONObject item, JSONObject fallback, String side) {
        return (float) (item != null && item.has(side) ? item.optDouble(side, 0)
                : fallback == null ? 0 : fallback.optDouble(side, 0));
    }

    private static RectF rect(JSONObject value, float w, float h) throws Exception {
        float x = (float) value.getDouble("x"), y = (float) value.getDouble("y");
        return new RectF(x / w, y / h, (x + (float) value.getDouble("width")) / w,
                (y + (float) value.getDouble("height")) / h);
    }

    private static Bitmap artwork(Context context, ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) return null;
        File temp = File.createTempFile("skin-image-", ".part", context.getCacheDir());
        try {
            try (InputStream input = zip.getInputStream(entry); var output = Files.newOutputStream(temp.toPath())) {
                GameStore.transfer(input, output, MAX_ART);
            }
            if (name.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY);
                     PdfRenderer pdf = new PdfRenderer(fd);
                     PdfRenderer.Page page = pdf.openPage(0)) {
                    float ratio = MAX_BITMAP_EDGE / (float) Math.max(page.getWidth(), page.getHeight());
                    Bitmap result = Bitmap.createBitmap(Math.max(1, (int) (page.getWidth() * ratio)),
                            Math.max(1, (int) (page.getHeight() * ratio)), Bitmap.Config.ARGB_8888);
                    result.eraseColor(Color.TRANSPARENT);
                    page.render(result, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    return result;
                }
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(temp.getPath(), options);
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > MAX_BITMAP_EDGE) options.inSampleSize *= 2;
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeFile(temp.getPath(), options);
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }
}
