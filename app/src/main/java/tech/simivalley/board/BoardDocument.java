package tech.simivalley.board;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PointF;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.IdentityHashMap;

final class BoardDocument {
    static final int WIDTH = 1600;
    static final int HEIGHT = 900;
    final ArrayList<Page> pages = new ArrayList<>();
    int current;

    BoardDocument() { pages.add(new Page()); }

    Page page() { return pages.get(current); }

    static final class Page {
        final ArrayList<Item> items = new ArrayList<>();
        int paper = Color.rgb(255, 255, 251);
        int grid = 1;
        Bitmap background;

        Page copy() {
            Page page = new Page();
            page.paper = paper;
            page.grid = grid;
            page.background = background;
            for (Item item : items) page.items.add(item.copy());
            return page;
        }
    }

    static final class Item {
        String kind;
        String text = "";
        int color;
        float width;
        boolean smooth = true;
        float x, y, w, h;
        ArrayList<PointF> points = new ArrayList<>();
        Bitmap image;

        Item(String kind, int color, float width) {
            this.kind = kind;
            this.color = color;
            this.width = width;
        }

        Item copy() {
            Item item = new Item(kind, color, width);
            item.text = text;
            item.smooth = smooth;
            item.x = x;
            item.y = y;
            item.w = w;
            item.h = h;
            item.points = new ArrayList<>(points);
            item.image = image;
            return item;
        }
    }

    BoardDocument copy() {
        BoardDocument result = new BoardDocument();
        result.pages.clear();
        result.current = current;
        for (Page page : pages) result.pages.add(page.copy());
        return result;
    }

    String encode() throws JSONException {
        JSONObject document = new JSONObject();
        document.put("format", "simi-board");
        document.put("version", 1);
        document.put("current", current);
        IdentityHashMap<Bitmap, Integer> imageIds = new IdentityHashMap<>();
        JSONArray images = new JSONArray();
        JSONArray data = new JSONArray();
        for (Page page : pages) {
            JSONObject pageData = new JSONObject();
            pageData.put("paper", page.paper);
            pageData.put("grid", page.grid);
            pageData.put("background", imageId(page.background, imageIds, images));
            JSONArray objects = new JSONArray();
            for (Item item : page.items) {
                JSONObject object = new JSONObject();
                object.put("kind", item.kind);
                object.put("color", item.color);
                object.put("width", item.width);
                object.put("text", item.text);
                object.put("smooth", item.smooth);
                object.put("bounds", new JSONArray(new double[]{item.x, item.y, item.w, item.h}));
                object.put("image", imageId(item.image, imageIds, images));
                JSONArray points = new JSONArray();
                for (PointF point : item.points) {
                    points.put((double) point.x);
                    points.put((double) point.y);
                }
                object.put("points", points);
                objects.put(object);
            }
            pageData.put("items", objects);
            data.put(pageData);
        }
        document.put("pages", data);
        document.put("images", images);
        return document.toString();
    }

    private static int imageId(Bitmap image, IdentityHashMap<Bitmap, Integer> ids, JSONArray images) {
        if (image == null) return -1;
        Integer existing = ids.get(image);
        if (existing != null) return existing;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        image.compress(Bitmap.CompressFormat.PNG, 100, bytes);
        int id = images.length();
        ids.put(image, id);
        images.put(Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP));
        return id;
    }

    static BoardDocument decode(String json) throws JSONException {
        JSONObject data = new JSONObject(json);
        if (!"simi-board".equals(data.optString("format")) || data.optInt("version") != 1) {
            throw new JSONException("Unsupported board format");
        }
        JSONArray imageData = data.getJSONArray("images");
        Bitmap[] images = new Bitmap[imageData.length()];
        for (int i = 0; i < images.length; i++) {
            byte[] bytes = Base64.decode(imageData.getString(i), Base64.DEFAULT);
            BitmapFactory.Options size = new BitmapFactory.Options();
            size.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, size);
            if (size.outWidth <= 0 || size.outHeight <= 0) throw new JSONException("Invalid image");
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = Math.max(1, Math.max(size.outWidth, size.outHeight) / 1600);
            images[i] = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        }
        JSONArray pages = data.getJSONArray("pages");
        if (pages.length() < 1 || pages.length() > 100) throw new JSONException("Invalid page count");
        BoardDocument board = new BoardDocument();
        board.pages.clear();
        for (int i = 0; i < pages.length(); i++) {
            JSONObject pageData = pages.getJSONObject(i);
            Page page = new Page();
            page.paper = pageData.getInt("paper");
            page.grid = pageData.getInt("grid");
            page.background = readImage(images, pageData.getInt("background"));
            JSONArray items = pageData.getJSONArray("items");
            for (int j = 0; j < items.length(); j++) {
                JSONObject itemData = items.getJSONObject(j);
                Item item = new Item(itemData.getString("kind"), itemData.getInt("color"),
                        (float) itemData.getDouble("width"));
                item.text = itemData.getString("text");
                item.smooth = itemData.optBoolean("smooth", true);
                JSONArray bounds = itemData.getJSONArray("bounds");
                item.x = number(bounds, 0);
                item.y = number(bounds, 1);
                item.w = number(bounds, 2);
                item.h = number(bounds, 3);
                item.image = readImage(images, itemData.getInt("image"));
                JSONArray points = itemData.getJSONArray("points");
                for (int k = 0; k < points.length(); k += 2) {
                    item.points.add(new PointF(number(points, k), number(points, k + 1)));
                }
                page.items.add(item);
            }
            board.pages.add(page);
        }
        board.current = Math.max(0, Math.min(board.pages.size() - 1, data.getInt("current")));
        return board;
    }

    private static Bitmap readImage(Bitmap[] images, int id) throws JSONException {
        if (id < 0) return null;
        if (id >= images.length) throw new JSONException("Invalid image reference");
        return images[id];
    }

    private static float number(JSONArray values, int index) throws JSONException {
        double value = values.getDouble(index);
        if (!Double.isFinite(value) || Math.abs(value) > 1000000) {
            throw new JSONException("Invalid coordinate");
        }
        return (float) value;
    }
}
