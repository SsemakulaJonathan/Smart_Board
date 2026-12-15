package tech.simivalley.board;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.util.AtomicFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

final class BoardFiles {
    private static final int FILE_LIMIT = 64 * 1024 * 1024;

    static String readText(InputStream input) throws IOException {
        try (ByteArrayOutputStream data = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (data.size() + count > FILE_LIMIT) throw new IOException("Board file exceeds 64 MB");
                data.write(buffer, 0, count);
            }
            return data.toString(StandardCharsets.UTF_8.name());
        }
    }

    static void autosave(AtomicFile file, BoardDocument document) throws Exception {
        byte[] data = document.encode().getBytes(StandardCharsets.UTF_8);
        if (data.length > FILE_LIMIT) throw new IOException("Board file exceeds 64 MB");
        java.io.FileOutputStream output = file.startWrite();
        try {
            output.write(data);
            file.finishWrite(output);
        } catch (IOException failure) {
            file.failWrite(output);
            throw failure;
        }
    }

    static Bitmap readImage(android.content.ContentResolver resolver, android.net.Uri uri) throws IOException {
        BitmapFactory.Options size = new BitmapFactory.Options();
        size.inJustDecodeBounds = true;
        try (InputStream stream = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(stream, null, size);
        }
        if (size.outWidth <= 0 || size.outHeight <= 0) throw new IOException("Unable to read image");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (Math.max(size.outWidth, size.outHeight) / options.inSampleSize > 1800) options.inSampleSize *= 2;
        try (InputStream stream = resolver.openInputStream(uri)) {
            Bitmap bitmap = BitmapFactory.decodeStream(stream, null, options);
            if (bitmap == null) throw new IOException("Unable to read image");
            return bitmap;
        }
    }

    static ArrayList<BoardDocument.Page> readPdf(ParcelFileDescriptor descriptor, int limit) throws IOException {
        ArrayList<BoardDocument.Page> pages = new ArrayList<>();
        try (PdfRenderer renderer = new PdfRenderer(descriptor)) {
            if (renderer.getPageCount() > limit) throw new IOException("PDF exceeds remaining page capacity");
            float pixelBudget = 12_000_000f / Math.max(1, renderer.getPageCount());
            for (int i = 0; i < renderer.getPageCount(); i++) {
                try (PdfRenderer.Page pdf = renderer.openPage(i)) {
                    float scale = Math.min(1200f / pdf.getWidth(), 760f / pdf.getHeight());
                    scale = Math.min(scale, (float) Math.sqrt(pixelBudget / ((double) pdf.getWidth() * pdf.getHeight())));
                    Bitmap image = Bitmap.createBitmap(Math.max(1, Math.round(pdf.getWidth()*scale)),
                            Math.max(1, Math.round(pdf.getHeight()*scale)), Bitmap.Config.ARGB_8888);
                    image.eraseColor(android.graphics.Color.WHITE);
                    pdf.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    BoardDocument.Page page = new BoardDocument.Page();
                    page.grid = 0;
                    BoardDocument.Item item = new BoardDocument.Item("image", 0, 1);
                    item.image = image;
                    item.w = image.getWidth();
                    item.h = image.getHeight();
                    item.x = (BoardDocument.WIDTH - item.w) / 2;
                    item.y = (BoardDocument.HEIGHT - item.h) / 2;
                    page.items.add(item);
                    pages.add(page);
                }
            }
        }
        return pages;
    }

    static void writePdf(BoardView renderer, BoardDocument board, OutputStream output) throws IOException {
        PdfDocument pdf = new PdfDocument();
        try {
            for (int i = 0; i < board.pages.size(); i++) {
                PdfDocument.PageInfo layout = new PdfDocument.PageInfo.Builder(800, 450, i + 1).create();
                PdfDocument.Page page = pdf.startPage(layout);
                Canvas canvas = page.getCanvas();
                canvas.scale(.5f, .5f);
                try { renderer.renderPage(canvas, board.pages.get(i)); }
                finally { pdf.finishPage(page); }
            }
            pdf.writeTo(output);
        } finally {
            pdf.close();
        }
    }

    static void writePng(BoardView renderer, BoardDocument.Page page, OutputStream output) throws IOException {
        Bitmap bitmap = Bitmap.createBitmap(BoardDocument.WIDTH, BoardDocument.HEIGHT, Bitmap.Config.ARGB_8888);
        try {
            renderer.renderPage(new Canvas(bitmap), page);
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("PNG export failed");
        } finally {
            bitmap.recycle();
        }
    }
}
