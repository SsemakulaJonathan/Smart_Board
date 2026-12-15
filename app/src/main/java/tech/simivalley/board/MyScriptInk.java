package tech.simivalley.board;

import android.content.Context;
import android.graphics.PointF;
import android.util.AtomicFile;

import com.myscript.iink.Engine;
import com.myscript.iink.IRecognizerListener;
import com.myscript.iink.MimeType;
import com.myscript.iink.PointerEvent;
import com.myscript.iink.PointerEventType;
import com.myscript.iink.PointerType;
import com.myscript.iink.Recognizer;
import com.myscript.iink.RecognizerError;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class MyScriptInk implements AutoCloseable {
    private static final String EMBEDDED_CERTIFICATE = "myscript/certificate.bin";
    private static final int MAX_CERTIFICATE_FILE = 2 * 1024 * 1024;
    private static final float MM_PER_BOARD_UNIT = 25.4f / 96f;
    private static final Pattern BYTE_ARRAY = Pattern.compile(
            "(?:new\\s+byte\\s*\\[\\s*\\]|byte\\s*\\[\\s*\\]\\s+\\w+\\s*=)\\s*\\{([^\\x7b\\x7d]+)\\x7d");
    private static final Pattern BYTE_LITERAL = Pattern.compile(
            "(?:\\(\\s*byte\\s*\\)\\s*)?(-?(?:0[xX][0-9a-fA-F]{1,2}|[0-9]{1,3}))");
    private final Context context;
    private final AtomicFile certificate;
    private final boolean embeddedCertificate;
    private Engine engine;

    MyScriptInk(Context context) {
        this.context = context.getApplicationContext();
        certificate = new AtomicFile(new File(context.getFilesDir(), "myscript.certificate"));
        embeddedCertificate = hasEmbeddedCertificate();
    }

    private boolean hasEmbeddedCertificate() {
        try (InputStream input = context.getAssets().open(EMBEDDED_CERTIFICATE)) {
            return input.read() != -1;
        } catch (IOException missing) {
            return false;
        }
    }

    boolean hasCertificate() {
        return embeddedCertificate || certificate.getBaseFile().isFile();
    }

    // Native SDK calls and certificate writes are serialized by BoardActivity's recognition executor.
    void prepare() throws IOException {
        if (engine != null) return;
        try (InputStream input = certificate.getBaseFile().isFile()
                ? certificate.openRead()
                : context.getAssets().open(EMBEDDED_CERTIFICATE)) {
            engine = openEngine(readLimited(input));
        }
    }

    void installCertificate(InputStream input) throws IOException {
        byte[] candidate = decodeCertificate(readLimited(input));
        Engine candidateEngine = openEngine(candidate);
        try {
            FileOutputStream output = certificate.startWrite();
            try {
                output.write(candidate);
                certificate.finishWrite(output);
            } catch (IOException failure) {
                certificate.failWrite(output);
                throw failure;
            }
        } catch (IOException | RuntimeException failure) {
            candidateEngine.close();
            throw failure;
        }
        close();
        engine = candidateEngine;
    }

    private Engine openEngine(byte[] bytes) {
        Engine candidate = Engine.create(bytes);
        if (candidate == null) throw new IllegalArgumentException("MyScript could not open the certificate");
        try {
            String conf = "zip://" + context.getPackageCodePath() + "!/assets/myscript/conf";
            candidate.getConfiguration().setStringArray("recognizer.configuration-manager.search-path",
                    new String[]{conf});
            candidate.getConfiguration().setString("recognizer.lang", "en_US");
            candidate.getConfiguration().setString("content-package.temp-folder",
                    context.getCacheDir().getAbsolutePath());
            try (Recognizer probe = newTextRecognizer(candidate)) {
                probe.getSupportedResultMimeTypes();
            }
            return candidate;
        } catch (RuntimeException | LinkageError error) {
            candidate.close();
            throw error;
        }
    }

    String recognize(List<List<PointF>> strokes) throws Exception {
        prepare();
        ArrayList<PointerEvent> events = new ArrayList<>();
        long time = 0;
        int id = 0;
        for (List<PointF> stroke : strokes) {
            if (stroke.isEmpty()) continue;
            int end = stroke.size() - 1;
            events.add(event(stroke.get(0), PointerEventType.DOWN, time, id));
            for (int i = 1; i < end; i++) {
                time += 8;
                events.add(event(stroke.get(i), PointerEventType.MOVE, time, id));
            }
            time += 8;
            events.add(event(stroke.get(end), PointerEventType.UP, time, id));
            time += 35;
            id++;
        }
        if (events.isEmpty()) return "";
        try (Recognizer recognizer = newTextRecognizer(engine)) {
            AtomicReference<RecognizerError> failure = new AtomicReference<>();
            recognizer.addListener(new IRecognizerListener() {
                @Override public void resultChanged(Recognizer source, String result) { }

                @Override public void onError(Recognizer source, RecognizerError code, String message) {
                    failure.compareAndSet(null, code);
                }
            });
            recognizer.pointerEvents(events.toArray(new PointerEvent[0]));
            recognizer.waitForIdle();
            if (failure.get() != null) {
                throw new IOException("MyScript recognition error " + failure.get());
            }
            String result = recognizer.getResult(MimeType.JIIX);
            return result.isEmpty() ? "" : new JSONObject(result).optString("label", "").trim();
        }
    }

    private static Recognizer newTextRecognizer(Engine engine) {
        return engine.createRecognizer(MM_PER_BOARD_UNIT, MM_PER_BOARD_UNIT, "Text");
    }

    private static PointerEvent event(PointF point, PointerEventType type, long time, int id) {
        PointerEvent event = new PointerEvent();
        event.x = point.x;
        event.y = point.y;
        event.eventType = type;
        event.t = time;
        event.f = .5f;
        event.pointerId = id;
        event.pointerType = PointerType.PEN;
        return event;
    }

    private static byte[] readLimited(InputStream input) throws IOException {
        if (input == null) throw new IOException("Could not open the certificate file");
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (data.size() + count > MAX_CERTIFICATE_FILE) throw new IOException("Certificate file is too large");
            data.write(buffer, 0, count);
        }
        if (data.size() == 0) throw new IOException("Certificate file is empty");
        return data.toByteArray();
    }

    // Read the generated Java certificate as byte literals. It is never loaded or executed as Java code.
    static byte[] decodeCertificate(byte[] input) throws IOException {
        String source = new String(input, StandardCharsets.UTF_8);
        if (!source.contains("MyCertificate") && !source.contains("byte[]")) return input;
        String stripped = source.replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", "");
        Matcher arrays = BYTE_ARRAY.matcher(stripped);
        if (!arrays.find()) throw new IOException("MyCertificate.java does not contain a byte array");
        String literals = arrays.group(1).trim().replaceFirst(",$", "");
        if (arrays.find()) throw new IOException("Expected one certificate byte array");
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        String[] tokens = literals.split(",");
        for (String token : tokens) {
            Matcher entry = BYTE_LITERAL.matcher(token.trim());
            if (!entry.matches()) throw new IOException("Invalid certificate byte");
            String literal = entry.group(1);
            int value;
            if (literal.startsWith("0x") || literal.startsWith("0X")) value = Integer.parseInt(literal.substring(2), 16);
            else value = Integer.parseInt(literal);
            if (value < -128 || value > 255) throw new IOException("Certificate byte out of range");
            data.write(value);
        }
        if (data.size() == 0) throw new IOException("Certificate file is empty");
        return data.toByteArray();
    }

    @Override public void close() {
        if (engine == null) return;
        engine.close();
        engine = null;
    }
}
