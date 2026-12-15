package tech.simivalley.board;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.*;
import android.util.AtomicFile;
import android.view.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.vision.digitalink.recognition.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static tech.simivalley.board.BoardDocument.*;

public final class BoardActivity extends Activity implements BoardView.Listener {
    private static final int GREEN = 0xff177347, FOREST = 0xff112d22, BASE = 0xfff4f7f4;
    private static final int LINE = 0xffd8e4db, TEXT = 0xff1d3428, MUTED = 0xff526d60;
    private static final int WHITE = 0xffffffff, MINT = 0xffdbefe2;
    private static final int OPEN = 1, SAVE = 2, PDF = 3, PNG = 4, IMAGE = 5, BACKGROUND = 6, IMPORT_PDF = 7, IMPORT_MYSCRIPT = 8;
    private static final int[] STANDARD_COLORS = {0xff172b24, 0xff177347, 0xffbe363b, 0xff1e66c0, 0xffe2a20b, 0xff8247af, 0xffffffff};
    private static final int[] ACCESSIBLE_COLORS = {0xff172b24, 0xff0072b2, 0xffd55e00, 0xff009e73, 0xffe69f00, 0xffcc79a7, 0xffffffff};
    private static final String[] TOOLS = {"pen", "marker", "select", "erase", "pan"};
    private static final String[] LABELS = {"Pen", "Marker", "Select", "Erase", "Pan"};
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService inkIo = Executors.newSingleThreadExecutor();
    private final ArrayList<Item> pendingInk = new ArrayList<>();
    private final Map<String, TextView> toolButtons = new HashMap<>();
    private final Runnable storeLater = this::storeDraft;
    private final Runnable recognizeLater = this::recognizeInk;
    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            if (clock != null) clock.setText(DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date()));
            handler.postDelayed(this, 15000);
        }
    };
    private BoardView board, renderer;
    private SharedPreferences prefs;
    private AtomicFile draft;
    private LinearLayout colors, selectionControls;
    private TextView pageLabel, status, clock, undo, redo, previous, next, currentZoom;
    private boolean accessibleColors, clockVisible, transcribe, modelReady, savingErrorShown, closing;
    private LocalShare localShare;
    private DigitalInkRecognizer recognizer;
    private DigitalInkRecognitionModel pendingGoogleModel;
    private ConnectivityManager connectivity;
    private Network googleAttemptNetwork;
    private boolean googleDownloadRunning;
    private final ConnectivityManager.NetworkCallback handwritingNetwork = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
            handler.post(BoardActivity.this::resumeGoogleModelDownload);
        }

        @Override public void onLost(Network network) {
            handler.post(BoardActivity.this::resumeGoogleModelDownload);
        }
    };
    private MyScriptInk myScript;
    private boolean useMyScript;
    private int inkGeneration;
    private CountDownTimer timer;
    private int revision;
    private Page inkPage;
    private String language = "en-US";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("board_settings", MODE_PRIVATE);
        connectivity = getSystemService(ConnectivityManager.class);
        draft = new AtomicFile(new File(getFilesDir(), "last-board.simi"));
        board = new BoardView(this);
        renderer = new BoardView(this);
        board.smooth = prefs.getBoolean("smooth", true);
        board.multi = prefs.getBoolean("multi", false);
        board.stylusOnly = prefs.getBoolean("stylus", false);
        board.palmReject = prefs.getBoolean("palm", false);
        board.smartShape = prefs.getBoolean("shape", false);
        accessibleColors = prefs.getBoolean("accessible", false);
        clockVisible = prefs.getBoolean("clock", false);
        language = prefs.getString("language", "en-US");
        useMyScript = prefs.getBoolean("use_myscript", false);
        myScript = new MyScriptInk(this);
        board.listener = this;
        buildInterface();
        restoreDraft();
        if (prefs.getBoolean("transcribe", false)) prepareInk();
        handler.post(clockTick);
        immersive();
    }

    @Override protected void onStart() {
        super.onStart();
        connectivity.registerDefaultNetworkCallback(handwritingNetwork);
        resumeGoogleModelDownload();
    }

    @Override protected void onStop() {
        connectivity.unregisterNetworkCallback(handwritingNetwork);
        super.onStop();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) immersive();
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private void buildInterface() {
        LinearLayout root = column(BASE);
        LinearLayout header = row(FOREST);
        header.setPadding(dp(12), 0, dp(12), 0);
        ImageView logo = new ImageView(this);
        logo.setImageBitmap(cropLogo());
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("Simi Valley Tech");
        logo.setBackground(round(WHITE, 8, 0));
        logo.setPadding(dp(8), dp(4), dp(8), dp(4));
        header.addView(logo, new LinearLayout.LayoutParams(dp(99), dp(36)));
        TextView title = label("Simi Board", 21, WHITE, true);
        title.setPadding(dp(14), 0, dp(10), 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -1, 1));
        clock = label("", 14, 0xffb8d5c6, false);
        clock.setPadding(dp(6), 0, dp(12), 0);
        clock.setVisibility(clockVisible ? View.VISIBLE : View.GONE);
        header.addView(clock, new LinearLayout.LayoutParams(-2, -1));
        header.addView(button("File", true, this::fileMenu));
        header.addView(button("Share", true, this::shareMenu));
        header.addView(button("Settings", true, this::settings));
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(58)));

        LinearLayout work = row(BASE);
        work.setGravity(Gravity.FILL_VERTICAL);
        LinearLayout tools = column(BASE);
        tools.setPadding(dp(6), dp(5), dp(6), dp(4));
        for (int i = 0; i < TOOLS.length; i++) {
            String key = TOOLS[i];
            TextView control = button(LABELS[i], false, () -> chooseTool(key));
            control.setCompoundDrawablesWithIntrinsicBounds(null, new ToolIcon(key), null, null);
            control.setGravity(Gravity.CENTER);
            control.setPadding(dp(2), dp(5), dp(2), dp(3));
            control.setCompoundDrawablePadding(dp(1));
            control.setOnLongClickListener(v -> {
                brushMenu();
                return true;
            });
            toolButtons.put(key, control);
            LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(-1, 0, 1);
            slot.bottomMargin = dp(2);
            tools.addView(control, slot);
        }
        TextView add = button("+ Insert", false, this::insertMenu);
        tools.addView(add, new LinearLayout.LayoutParams(-1, dp(42)));
        work.addView(tools, new LinearLayout.LayoutParams(dp(76), -1));

        FrameLayout surface = new FrameLayout(this);
        surface.addView(board, new FrameLayout.LayoutParams(-1, -1));
        selectionControls = row(FOREST);
        selectionControls.setBackground(round(FOREST, 10, 0));
        selectionControls.addView(button("Edit", true, this::editSelected));
        selectionControls.addView(button("Copy", true, this::duplicateSelection));
        selectionControls.addView(button("Resize", true, this::resizeSelection));
        selectionControls.addView(button("Delete", true, this::deleteSelection));
        FrameLayout.LayoutParams floating = new FrameLayout.LayoutParams(-2, dp(44), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        floating.topMargin = dp(7);
        surface.addView(selectionControls, floating);
        selectionControls.setVisibility(View.GONE);
        work.addView(surface, new LinearLayout.LayoutParams(0, -1, 1));
        root.addView(work, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bottom = row(BASE);
        bottom.setPadding(dp(8), 0, dp(8), 0);
        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        LinearLayout edit = row(BASE);
        colors = row(BASE);
        edit.addView(colors);
        edit.addView(button("Width", false, this::brushMenu));
        undo = button("Undo", false, board::undo);
        redo = button("Redo", false, board::redo);
        edit.addView(undo);
        edit.addView(redo);
        status = label("", 12, MUTED, false);
        status.setPadding(dp(8), 0, dp(8), 0);
        edit.addView(status);
        scroller.addView(edit);
        bottom.addView(scroller, new LinearLayout.LayoutParams(0, -2, 1));

        currentZoom = button("Fit", false, this::zoomMenu);
        bottom.addView(currentZoom);
        previous = button("‹", false, () -> navigate(-1));
        previous.setContentDescription("Previous page");
        bottom.addView(previous);
        pageLabel = button("", false, this::pagesMenu);
        bottom.addView(pageLabel);
        next = button("›", false, () -> navigate(1));
        next.setContentDescription("Next page");
        bottom.addView(next);
        TextView addPage = button("+ Page", false, this::addPage);
        addPage.setBackground(touch(GREEN, 0x55ffffff));
        addPage.setTextColor(WHITE);
        bottom.addView(addPage);
        root.addView(bottom, new LinearLayout.LayoutParams(-1, dp(53)));
        setContentView(root);
        renderPalette();
        refresh();
    }

    private Bitmap cropLogo() {
        Bitmap bitmap = BitmapFactory.decodeResource(getResources(), R.drawable.simi_logo);
        int minX = bitmap.getWidth(), minY = bitmap.getHeight(), maxX = -1, maxY = -1;
        for (int y = 0; y < bitmap.getHeight(); y++) {
            for (int x = 0; x < bitmap.getWidth(); x++) {
                if (Color.alpha(bitmap.getPixel(x, y)) <= 30) continue;
                minX = Math.min(minX, x); minY = Math.min(minY, y);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
            }
        }
        return maxX < minX ? bitmap : Bitmap.createBitmap(bitmap, minX, minY, maxX-minX+1, maxY-minY+1);
    }

    private void renderPalette() {
        colors.removeAllViews();
        int[] palette = accessibleColors ? ACCESSIBLE_COLORS : STANDARD_COLORS;
        String[] names = accessibleColors
                ? new String[]{"Ink", "Blue", "Vermilion", "Green", "Orange", "Purple", "White"}
                : new String[]{"Ink", "Green", "Red", "Blue", "Gold", "Purple", "White"};
        for (int i = 0; i < palette.length; i++) {
            final int color = palette[i];
            FrameLayout cell = new FrameLayout(this);
            cell.setContentDescription(names[i] + " ink");
            cell.setFocusable(true);
            View dot = new View(this);
            dot.setBackground(round(color, 30, color == WHITE ? LINE : 0));
            cell.addView(dot, new FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER));
            cell.setBackground(touch(board.ink == color ? MINT : BASE, 0x33177347));
            cell.setOnClickListener(v -> {
                board.ink = color;
                renderPalette();
            });
            cell.setSelected(board.ink == color);
            colors.addView(cell, new LinearLayout.LayoutParams(dp(37), dp(44)));
        }
        TextView custom = button("+", false, this::customColor);
        custom.setContentDescription("Custom ink color");
        colors.addView(custom);
    }

    private void chooseTool(String tool) {
        if (tool.equals("pen") && ("pen".equals(board.tool) || "pencil".equals(board.tool))) {
            brushMenu();
            return;
        }
        board.setTool(tool);
        refresh();
    }

    private void refresh() {
        pageLabel.setText((board.document.current + 1) + " / " + board.document.pages.size());
        previous.setEnabled(board.document.current > 0);
        next.setEnabled(board.document.current + 1 < board.document.pages.size());
        undo.setEnabled(!board.undo.isEmpty());
        redo.setEnabled(!board.redo.isEmpty());
        for (TextView control : new TextView[]{previous, next, undo, redo}) control.setAlpha(control.isEnabled() ? 1f : .42f);
        for (Map.Entry<String, TextView> entry : toolButtons.entrySet()) {
            boolean active = board.tool.equals(entry.getKey()) || ("pencil".equals(board.tool) && "pen".equals(entry.getKey()));
            entry.getValue().setBackground(touch(active ? MINT : BASE, 0x33177347));
            entry.getValue().setTextColor(active ? GREEN : TEXT);
            entry.getValue().setSelected(active);
            if ("pen".equals(entry.getKey())) entry.getValue().setText("pencil".equals(board.tool) ? "Pencil" : "Pen");
        }
    }

    @Override public void changed() {
        revision++;
        refresh();
        handler.removeCallbacks(storeLater);
        handler.postDelayed(storeLater, 650);
    }

    @Override public void selectionChanged(boolean selected) {
        if (selectionControls != null) selectionControls.setVisibility(selected ? View.VISIBLE : View.GONE);
    }

    private void restoreDraft() {
        if (!draft.getBaseFile().exists()) return;
        try (InputStream data = draft.openRead()) {
            board.document = BoardDocument.decode(BoardFiles.readText(data));
            refresh();
            board.invalidate();
        } catch (Exception ignored) {
            toast("The previous board could not be restored");
        }
    }

    private void storeDraft() {
        if (revision == 0 || io.isShutdown()) return;
        BoardDocument snapshot = board.document.copy();
        io.execute(() -> {
            try { BoardFiles.autosave(draft, snapshot); }
            catch (Exception error) {
                runOnUiThread(() -> {
                    if (!savingErrorShown && !isDestroyed()) {
                        savingErrorShown = true;
                        toast("Autosave failed. Use File to save a copy.");
                    }
                });
            }
        });
    }

    private void fileMenu() {
        choices("Board files", new String[]{"New board", "Open Simi board", "Save editable board", "Import PDF as pages",
                "Export as PDF", "Export current page as PNG", "Exit"}, i -> {
            switch (i) {
                case 0: confirm("Start a new board?", () -> board.open(new BoardDocument())); break;
                case 1: pickFile(OPEN, "*/*"); break;
                case 2: createFile(SAVE, "application/octet-stream", "Simi-Board.simi"); break;
                case 3: pickFile(IMPORT_PDF, "application/pdf"); break;
                case 4: createFile(PDF, "application/pdf", "Simi-Board.pdf"); break;
                case 5: createFile(PNG, "image/png", "Simi-Board.png"); break;
                case 6: finish(); break;
                default: break;
            }
        });
    }

    private void shareMenu() {
        choices("Share board", new String[]{"QR code on this network", "Send PDF with Android share", "Save PDF to a file"}, i -> {
            if (i == 2) createFile(PDF, "application/pdf", "Simi-Board.pdf");
            else publishPdf(i == 0);
        });
    }

    private void publishPdf(boolean qr) {
        BoardDocument snapshot = board.document.copy();
        toast("Preparing PDF…");
        io.execute(() -> {
            File folder = new File(getCacheDir(), "exports");
            try {
                if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Unable to create export directory");
                File file = File.createTempFile("Simi-Board-", ".pdf", folder);
                try (FileOutputStream output = new FileOutputStream(file)) {
                    BoardFiles.writePdf(renderer, snapshot, output);
                }
                if (qr) {
                    LocalShare share = new LocalShare(file);
                    Bitmap bitmap;
                    try { bitmap = share.qr(); }
                    catch (Exception error) { share.close(); throw error; }
                    runOnUiThread(() -> showQr(share, bitmap));
                } else {
                    runOnUiThread(() -> sendPdf(file));
                }
            } catch (Exception error) {
                showFailure("Sharing", error);
            }
        });
    }

    private void showQr(LocalShare share, Bitmap bitmap) {
        if (closing || isFinishing() || isDestroyed()) {
            share.close();
            return;
        }
        if (localShare != null) localShare.close();
        localShare = share;
        LinearLayout content = column(WHITE);
        content.setGravity(Gravity.CENTER);
        content.setPadding(dp(24), 0, dp(24), dp(12));
        ImageView image = new ImageView(this);
        image.setContentDescription("QR code for the board PDF");
        image.setImageBitmap(bitmap);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        content.addView(image, new LinearLayout.LayoutParams(dp(210), dp(210)));
        TextView desc = label("Scan from a device on the same network. The link is available while this window is open.", 14, TEXT, false);
        desc.setGravity(Gravity.CENTER);
        content.addView(desc);
        TextView link = label(share.url, 12, MUTED, false);
        link.setTextIsSelectable(true);
        content.addView(link);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Scan to download the PDF")
                .setView(content).setPositiveButton("Done", null).create();
        dialog.setOnDismissListener(d -> {
            share.close();
            if (localShare == share) localShare = null;
        });
        dialog.show();
    }

    private void sendPdf(File file) {
        if (closing) return;
        Uri uri = FileProvider.getUriForFile(this, "tech.simivalley.board.exports", file);
        Intent share = new Intent(Intent.ACTION_SEND).setType("application/pdf")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        share.setClipData(android.content.ClipData.newUri(getContentResolver(), "Simi Board PDF", uri));
        launch(Intent.createChooser(share, "Send board PDF"), -1);
    }

    private void pickFile(int request, String type) {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(type)
                .addCategory(Intent.CATEGORY_OPENABLE);
        launch(picker, request);
    }

    private void createFile(int request, String type, String name) {
        Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(type)
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, name);
        launch(picker, request);
    }

    private void launch(Intent intent, int request) {
        try {
            if (request < 0) startActivity(intent);
            else startActivityForResult(intent, request);
        } catch (android.content.ActivityNotFoundException error) {
            toast("No compatible Android app is available for this action");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent returned) {
        super.onActivityResult(request, result, returned);
        if (result != RESULT_OK || returned == null || returned.getData() == null) return;
        Uri uri = returned.getData();
        if (request == IMPORT_MYSCRIPT) {
            importMyScriptCertificate(uri);
            return;
        }
        BoardDocument snapshot = board.document.copy();
        Page capturedPage = board.document.page();
        int capturedRevision = revision;
        io.execute(() -> {
            try {
                switch (request) {
                    case OPEN:
                        try (InputStream stream = getContentResolver().openInputStream(uri)) {
                            BoardDocument opened = BoardDocument.decode(BoardFiles.readText(stream));
                            runOnUiThread(() -> {
                                if (closing) return;
                                if (revision == capturedRevision) board.open(opened);
                                else confirm("Replace the current board with the opened file?", () -> board.open(opened));
                            });
                        }
                        break;
                    case IMAGE: case BACKGROUND:
                        Bitmap image = BoardFiles.readImage(getContentResolver(), uri);
                        runOnUiThread(() -> applyImage(capturedPage, image, request == BACKGROUND));
                        break;
                    case IMPORT_PDF:
                        ArrayList<Page> pages;
                        try (ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(uri, "r")) {
                            if (descriptor == null) throw new IOException("Could not open PDF");
                            pages = BoardFiles.readPdf(descriptor, 100 - snapshot.pages.size());
                        }
                        runOnUiThread(() -> {
                            if (closing || pages.isEmpty()) return;
                            if (board.document.pages.size() + pages.size() > 100) { toast("Page limit reached"); return; }
                            board.checkpoint();
                            board.document.current = board.document.pages.size();
                            board.document.pages.addAll(pages);
                            board.clearSelection();
                            board.resetView();
                            board.changed();
                        });
                        break;
                    case SAVE: case PDF: case PNG:
                        try (OutputStream stream = getContentResolver().openOutputStream(uri, "wt")) {
                            if (stream == null) throw new IOException("Could not open the destination");
                            if (request == SAVE) stream.write(snapshot.encode().getBytes(StandardCharsets.UTF_8));
                            if (request == PDF) BoardFiles.writePdf(renderer, snapshot, stream);
                            if (request == PNG) BoardFiles.writePng(renderer, snapshot.page(), stream);
                        }
                        runOnUiThread(() -> toast("File saved"));
                        break;
                    default: break;
                }
            } catch (Exception error) {
                showFailure("File operation", error);
            }
        });
    }

    private void applyImage(Page page, Bitmap image, boolean background) {
        if (closing || !board.document.pages.contains(page)) return;
        board.checkpoint();
        if (background) page.background = image;
        else {
            Item item = new Item("image", 0, 1);
            item.image = image;
            float fit = Math.min(700f/image.getWidth(), 470f/image.getHeight());
            item.w = image.getWidth()*fit;
            item.h = image.getHeight()*fit;
            item.x = (WIDTH-item.w)/2;
            item.y = (HEIGHT-item.h)/2;
            page.items.add(item);
            if (page == board.document.page()) select(item);
        }
        board.changed();
    }

    private void navigate(int amount) { goToPage(board.document.current + amount); }

    private void goToPage(int index) {
        if (index < 0 || index >= board.document.pages.size()) return;
        board.clearSelection();
        board.document.current = index;
        board.resetView();
        board.changed();
    }

    private void addPage() {
        if (board.document.pages.size() >= 100) { toast("Page limit reached"); return; }
        board.checkpoint();
        Page page = new Page();
        page.paper = board.document.page().paper;
        page.grid = board.document.page().grid;
        board.document.pages.add(board.document.current + 1, page);
        goToPage(board.document.current + 1);
    }

    private void pagesMenu() {
        choices("Pages", new String[]{"Go to page", "Add page", "Duplicate this page", "Move this page",
                "Delete this page", "Clear page"}, i -> {
            switch (i) {
                case 0: choosePage("Go to page", this::goToPage); break;
                case 1: addPage(); break;
                case 2:
                    if (board.document.pages.size() >= 100) { toast("Page limit reached"); return; }
                    board.checkpoint();
                    board.document.pages.add(board.document.current + 1, board.document.page().copy());
                    goToPage(board.document.current + 1);
                    break;
                case 3:
                    choosePage("Move to page position", position -> {
                        int from = board.document.current;
                        if (position == from) return;
                        board.checkpoint();
                        Page page = board.document.pages.remove(from);
                        board.document.pages.add(position, page);
                        goToPage(position);
                    });
                    break;
                case 4:
                    confirm("Delete this page?", () -> {
                        board.checkpoint();
                        board.document.pages.remove(board.document.current);
                        if (board.document.pages.isEmpty()) board.document.pages.add(new Page());
                        goToPage(Math.min(board.document.current, board.document.pages.size() - 1));
                    });
                    break;
                case 5:
                    confirm("Clear everything on this page?", () -> {
                        board.checkpoint();
                        board.clearSelection();
                        board.document.page().items.clear();
                        board.changed();
                    });
                    break;
                default: break;
            }
        });
    }

    private void choosePage(String title, java.util.function.IntConsumer result) {
        String[] names = new String[board.document.pages.size()];
        for (int i = 0; i < names.length; i++) names[i] = "Page " + (i+1);
        choices(title, names, result);
    }

    private void brushMenu() {
        LinearLayout content = panel();
        TextView picked = label("Stroke width • " + (int)board.thickness, 15, TEXT, true);
        content.addView(picked);
        SeekBar width = new SeekBar(this);
        width.setMax(43);
        width.setProgress(Math.round(board.thickness)-2);
        width.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                board.thickness = progress + 2;
                picked.setText("Stroke width • " + (progress + 2));
            }
        });
        content.addView(width);
        LinearLayout group = row(WHITE);
        content.addView(group);
        for (String value : new String[]{"pen", "pencil", "marker", "erase"}) {
            group.addView(button(value.substring(0, 1).toUpperCase(Locale.ROOT) + value.substring(1), false, () -> {
                board.setTool(value);
                refresh();
            }));
        }
        new AlertDialog.Builder(this).setTitle("Drawing tools").setView(content)
                .setPositiveButton("Done", null).show();
    }

    private void customColor() {
        textPrompt("Custom ink color", String.format(Locale.ROOT, "#%06X", board.ink & 0xffffff), value -> {
            try { board.ink = Color.parseColor(value); renderPalette(); }
            catch (IllegalArgumentException error) { toast("Enter a color as #RRGGBB"); }
        });
    }

    private void zoomMenu() {
        choices("Canvas view", new String[]{"Fit page", "Zoom in", "Zoom out", "Pan tool"}, i -> {
            if (i == 0) board.resetView();
            if (i == 1 || i == 2) board.zoomAt(i == 1 ? 1.35f : .74f, board.getWidth()/2f, board.getHeight()/2f);
            if (i == 3) chooseTool("pan");
        });
    }

    private void insertMenu() {
        choices("Insert on this page", new String[]{"Shape", "Typed text", "Sticky note", "Table", "Picture",
                "Partition / template", "Coordinate axes", "Mind map", "Ruler", "Protractor", "Bar chart", "Timer", "Web search"}, i -> {
            switch (i) {
                case 0: shapes(); break;
                case 1: textPrompt("Insert text", "", text -> insert("text", text, board.ink, 36, 650, 112)); break;
                case 2: textPrompt("Sticky note", "", text -> insert("note", text, 0xffffecad, 28, 340, 190)); break;
                case 3: tableDialog(null); break;
                case 4: pickFile(IMAGE, "image/*"); break;
                case 5: partitions(); break;
                case 6: insert("axes", "", board.ink, 3, 450, 390); break;
                case 7: textPrompt("Central idea", "", text -> insert("mindmap", text, GREEN, 5, 420, 280)); break;
                case 8: insert("ruler", "", GREEN, 2, 550, 70); break;
                case 9: insert("protractor", "", GREEN, 2, 460, 230); break;
                case 10:
                    textPrompt("Bar chart values, separated by commas", "15, 30, 20, 40",
                            text -> insertChart(text, null));
                    break;
                case 11: timerDialog(); break;
                case 12:
                    textPrompt("Web search", "", query -> {
                        if (!query.isEmpty()) launch(new Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))), -1);
                    });
                    break;
                default: break;
            }
        });
    }

    private void shapes() {
        String[] options = {"Rectangle", "Ellipse", "Triangle", "Diamond", "Line", "Arrow", "Circle", "Star"};
        choices("Shapes", options, i -> {
            String kind = options[i].toLowerCase(Locale.ROOT);
            insert(kind, "", board.ink, board.thickness, i == 6 ? 235 : 330, i == 4 || i == 5 ? 0 : 235);
        });
    }

    private void insertChart(String text, Item existing) {
        String[] values = text.split(",");
        try {
            if (values.length > 12) throw new IllegalArgumentException();
            for (String value : values) {
                float number = Float.parseFloat(value.trim());
                if (!Float.isFinite(number) || number < 0 || number > 1000000) throw new IllegalArgumentException();
            }
            if (existing == null) insert("chart", text, GREEN, 4, 540, 350);
            else { board.checkpoint(); existing.text = text; board.changed(); }
        } catch (IllegalArgumentException error) {
            toast("Enter up to 12 positive numbers, separated by commas");
        }
    }

    private void partitions() {
        choices("Partitions and templates",
                new String[]{"Two columns", "Four quadrants", "SWOT analysis", "PEST analysis"}, i -> {
            String[] text = {"1|2", "2|2", "2|2|Strengths|Weaknesses|Opportunities|Threats",
                    "2|2|Political|Economic|Social|Technological"};
            insert("partition", text[i], GREEN, 4, 1260, 660);
        });
    }

    private void tableDialog(Item item) {
        LinearLayout content = panel();
        String[] parts = item == null ? new String[0] : item.text.split("\\|", -1);
        NumberPicker rows = numberPicker(parts.length > 0 ? Integer.parseInt(parts[0]) : 3);
        NumberPicker cols = numberPicker(parts.length > 1 ? Integer.parseInt(parts[1]) : 3);
        LinearLayout pickers = row(WHITE);
        pickers.addView(label("Rows", 14, TEXT, true));
        pickers.addView(rows);
        pickers.addView(label("   Columns", 14, TEXT, true));
        pickers.addView(cols);
        content.addView(pickers);
        EditText values = new EditText(this);
        values.setHint("Optional cell labels, one per line");
        values.setMaxLines(3);
        if (parts.length > 2) values.setText(android.text.TextUtils.join("\n", Arrays.copyOfRange(parts, 2, parts.length)));
        content.addView(values);
        new AlertDialog.Builder(this).setTitle(item == null ? "Insert table" : "Edit table")
                .setView(content).setNegativeButton("Cancel", null).setPositiveButton("Apply", (dialog, which) -> {
                    rows.clearFocus();
                    cols.clearFocus();
                    String labels = values.getText().toString().replace('|', ' ').replace('\n','|');
                    String data = rows.getValue() + "|" + cols.getValue() + "|" + labels;
                    if (item == null) insert("table", data, board.ink, 3, 640, 390);
                    else { board.checkpoint(); item.text = data; board.changed(); }
                }).show();
    }

    private NumberPicker numberPicker(int value) {
        NumberPicker picker = new NumberPicker(this);
        picker.setMinValue(1);
        picker.setMaxValue(12);
        picker.setValue(Math.max(1, Math.min(12, value)));
        return picker;
    }

    private void insert(String kind, String text, int color, float size, float w, float h) {
        if (("text".equals(kind) || "note".equals(kind) || "mindmap".equals(kind)) && text.isEmpty()) return;
        Item item = new Item(kind, color, size);
        item.text = text;
        item.w = w; item.h = h;
        item.x = (WIDTH-w)/2; item.y = (HEIGHT-h)/2;
        board.checkpoint();
        board.document.page().items.add(item);
        select(item);
        board.changed();
    }

    private void select(Item item) {
        board.clearSelection();
        board.setTool("select");
        board.selected.add(item);
        selectionChanged(true);
        board.invalidate();
    }

    private void editSelected() {
        if (board.selected.size() != 1) { toast("Select one object to edit it"); return; }
        Item item = board.selected.iterator().next();
        if ("text".equals(item.kind) || "note".equals(item.kind) || "mindmap".equals(item.kind)) {
            textPrompt("Edit content", item.text, text -> {
                board.checkpoint();
                item.text = text;
                board.changed();
            });
        } else if ("chart".equals(item.kind)) {
            textPrompt("Edit bar chart values", item.text, text -> insertChart(text, item));
        } else if ("table".equals(item.kind) || "partition".equals(item.kind)) {
            tableDialog(item);
        } else {
            choices("Selected object", new String[]{"Use current ink color", "Move to another page"}, i -> {
                if (i == 0) { board.checkpoint(); item.color = board.ink; board.changed(); }
                else choosePage("Move selected object to page", this::moveSelectionTo);
            });
        }
    }

    private void moveSelectionTo(int destination) {
        if (destination == board.document.current || board.selected.isEmpty()) return;
        board.checkpoint();
        Page page = board.document.page();
        Page target = board.document.pages.get(destination);
        for (Item item : page.items) if (board.selected.contains(item)) target.items.add(item);
        page.items.removeAll(board.selected);
        goToPage(destination);
    }

    private void duplicateSelection() {
        if (board.selected.isEmpty()) return;
        board.checkpoint();
        ArrayList<Item> copies = new ArrayList<>();
        for (Item item : board.document.page().items) {
            if (!board.selected.contains(item)) continue;
            Item copy = item.copy();
            BoardView.translate(copy, 24, 24);
            copies.add(copy);
        }
        board.document.page().items.addAll(copies);
        board.selected.clear();
        board.selected.addAll(copies);
        board.changed();
    }

    private void deleteSelection() {
        if (board.selected.isEmpty()) return;
        board.checkpoint();
        board.document.page().items.removeAll(board.selected);
        board.clearSelection();
        board.changed();
    }

    private void resizeSelection() {
        choices("Resize selection", new String[]{"Smaller (80%)", "Larger (125%)"}, i -> {
            if (board.selected.isEmpty()) return;
            float scale = i == 0 ? .8f : 1.25f;
            board.checkpoint();
            RectF bounds = null;
            for (Item item : board.selected) {
                if (bounds == null) bounds = BoardView.bounds(item);
                else bounds.union(BoardView.bounds(item));
            }
            float x = bounds.centerX(), y = bounds.centerY();
            for (Item item : board.selected) {
                item.x = x + (item.x - x)*scale;
                item.y = y + (item.y - y)*scale;
                item.w *= scale; item.h *= scale; item.width *= scale;
                for (int j = 0; j < item.points.size(); j++) {
                    PointF p = item.points.get(j);
                    item.points.set(j, new PointF(x + (p.x-x)*scale, y + (p.y-y)*scale));
                }
            }
            board.changed();
        });
    }

    private void settings() {
        choices("Settings", new String[]{"Writing and touch", "Canvas background", "Handwriting engine",
                "Handwriting language", "About Simi Board"}, i -> {
            if (i == 0) writingSettings();
            if (i == 1) backgroundSettings();
            if (i == 2) handwritingEngine();
            if (i == 3) languages();
            if (i == 4) new AlertDialog.Builder(this).setTitle("Simi Board")
                    .setMessage("Version 1.3\nSimi Valley Tech\nInteractive whiteboard for Android smart displays.")
                    .setPositiveButton("Done", null).show();
        });
    }

    private void writingSettings() {
        LinearLayout content = panel();
        toggle(content, "Smooth brush strokes", board.smooth, value -> {
            prefs.edit().putBoolean("smooth", value).apply();
            board.smooth = value;
            board.invalidate();
        });
        toggle(content, "Write with multiple touches", board.multi, value -> {
            board.multi = value;
            prefs.edit().putBoolean("multi", value).apply();
        });
        toggle(content, "Smart shapes", board.smartShape, value -> {
            board.smartShape = value;
            prefs.edit().putBoolean("shape", value).apply();
        });
        toggle(content, "Convert handwriting to text", transcribe, value -> {
            prefs.edit().putBoolean("transcribe", value).apply();
            if (value) prepareInk();
            else {
                transcribe = false;
                resetInk();
                status.setText("");
            }
        });
        toggle(content, "Pen writes, finger selects", board.stylusOnly, value -> {
            board.stylusOnly = value;
            prefs.edit().putBoolean("stylus", value).apply();
        });
        toggle(content, "Palm rejection", board.palmReject, value -> {
            board.palmReject = value;
            prefs.edit().putBoolean("palm", value).apply();
        });
        toggle(content, "Color-blind-friendly palette", accessibleColors, value -> {
            accessibleColors = value;
            prefs.edit().putBoolean("accessible", value).apply();
            renderPalette();
        });
        new AlertDialog.Builder(this).setTitle("Writing and touch").setView(scroll(content))
                .setPositiveButton("Done", null).show();
    }

    private void backgroundSettings() {
        LinearLayout content = panel();
        toggle(content, "Show time in the toolbar", clockVisible, value -> {
            clockVisible = value;
            clock.setVisibility(value ? View.VISIBLE : View.GONE);
            prefs.edit().putBoolean("clock", value).apply();
        });
        content.addView(button("Paper color", false, this::paperColors));
        content.addView(button("Grid pattern", false, this::gridPatterns));
        content.addView(button("Choose a background picture", false, () -> pickFile(BACKGROUND, "image/*")));
        content.addView(button("Remove background picture", false, () -> {
            board.checkpoint();
            board.document.page().background = null;
            board.changed();
        }));
        new AlertDialog.Builder(this).setTitle("Canvas background").setView(content)
                .setPositiveButton("Done", null).show();
    }

    private void paperColors() {
        String[] labels = {"Warm white", "Ivory", "Pale green", "Dark green", "Charcoal"};
        int[] colors = {0xfffffffb, 0xfffff2d6, 0xffe6f4ec, 0xff194634, 0xff222b27};
        choices("Paper color", labels, i -> {
            board.checkpoint();
            board.document.page().paper = colors[i];
            if (i >= 3 && board.ink == STANDARD_COLORS[0]) board.ink = Color.WHITE;
            else if (i < 3 && board.ink == Color.WHITE) board.ink = STANDARD_COLORS[0];
            renderPalette();
            board.changed();
        });
    }

    private void gridPatterns() {
        choices("Grid pattern", new String[]{"Plain", "Square grid", "Ruled", "Dots", "Music staff"}, i -> {
            board.checkpoint();
            board.document.page().grid = i;
            board.changed();
        });
    }

    private void handwritingEngine() {
        String myScriptOption = myScript.hasCertificate()
                ? "MyScript iink — English"
                : "MyScript iink — certificate required";
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Default handwriting engine")
                .setSingleChoiceItems(new String[]{"Google ML Kit", myScriptOption}, useMyScript ? 1 : 0,
                        (window, which) -> {
                            boolean selected = which == 1;
                            if (selected == useMyScript) {
                                if (!selected && transcribe && !modelReady && !googleDownloadRunning) prepareInk();
                                return;
                            }
                            useMyScript = selected;
                            prefs.edit().putBoolean("use_myscript", selected).apply();
                            if (transcribe) prepareInk();
                            else if (selected && !myScript.hasCertificate()) status.setText("MyScript needs a certificate");
                            else status.setText("");
                        })
                .setNeutralButton("Import MyScript certificate", (window, which) -> showCertificateImport())
                .setPositiveButton("Done", null)
                .create();
        dialog.show();
    }

    private void showCertificateImport() {
        new AlertDialog.Builder(this).setTitle("MyScript Android certificate")
                .setMessage("Choose the MyCertificate.java file issued for tech.simivalley.board, or its binary certificate.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Choose file", (window, which) -> pickFile(IMPORT_MYSCRIPT, "*/*"))
                .show();
    }

    private void importMyScriptCertificate(Uri uri) {
        status.setText("Checking MyScript certificate…");
        inkIo.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                myScript.installCertificate(input);
                runOnUiThread(() -> {
                    if (closing) return;
                    toast("MyScript certificate imported");
                    if (useMyScript && transcribe) prepareInk();
                    else status.setText("");
                });
            } catch (Exception | LinkageError failure) {
                runOnUiThread(() -> {
                    if (closing) return;
                    status.setText("MyScript certificate could not be imported");
                    new AlertDialog.Builder(this).setTitle("MyScript setup failed")
                            .setMessage("Check that the certificate was issued for tech.simivalley.board and that the board is online for activation.")
                            .setPositiveButton("Done", null).show();
                });
            }
        });
    }

    private void languages() {
        if (useMyScript) {
            new AlertDialog.Builder(this).setTitle("Handwriting language")
                    .setMessage("MyScript has the English (United States) model in this build. Google ML Kit has additional languages.")
                    .setPositiveButton("Done", null).show();
            return;
        }
        String[] labels = {"English", "Arabic", "Chinese (Simplified)", "French", "Japanese", "Spanish"};
        String[] codes = {"en-US", "ar", "zh-Hans", "fr", "ja", "es"};
        choices("Handwriting language", labels, i -> {
            language = codes[i];
            prefs.edit().putString("language", language).apply();
            if (transcribe) prepareInk();
        });
    }

    private void resetInk() {
        inkGeneration++;
        modelReady = false;
        pendingGoogleModel = null;
        googleAttemptNetwork = null;
        googleDownloadRunning = false;
        pendingInk.clear();
        handler.removeCallbacks(recognizeLater);
        if (recognizer != null) {
            recognizer.close();
            recognizer = null;
        }
    }

    private void prepareInk() {
        transcribe = true;
        resetInk();
        final int generation = inkGeneration;
        if (useMyScript) {
            prepareMyScript(generation);
            return;
        }
        status.setText("Checking Google handwriting model…");
        try {
            DigitalInkRecognitionModelIdentifier id = DigitalInkRecognitionModelIdentifier.fromLanguageTag(language);
            if (id == null) throw new IllegalArgumentException("No model for this language");
            DigitalInkRecognitionModel model = DigitalInkRecognitionModel.builder(id).build();
            RemoteModelManager.getInstance().isModelDownloaded(model)
                    .addOnSuccessListener(available -> {
                        if (!currentInk(generation)) return;
                        if (available) googleInkReady(model, generation);
                        else waitForGoogleModel(model, generation);
                    })
                    .addOnFailureListener(error -> waitForGoogleModel(model, generation));
        } catch (Exception error) {
            googleInkUnavailable(generation);
        }
    }

    private void waitForGoogleModel(DigitalInkRecognitionModel model, int generation) {
        if (!currentInk(generation)) return;
        pendingGoogleModel = model;
        resumeGoogleModelDownload();
    }

    private void resumeGoogleModelDownload() {
        if (closing || !transcribe || useMyScript || pendingGoogleModel == null) return;
        Network network = connectivity.getActiveNetwork();
        NetworkCapabilities capabilities = network == null ? null : connectivity.getNetworkCapabilities(network);
        if (capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            status.setText("Connect to the internet to download Google handwriting");
            if (!googleDownloadRunning) googleAttemptNetwork = null;
            return;
        }
        if (googleDownloadRunning) {
            status.setText("Downloading Google handwriting model…");
            return;
        }
        if (network.equals(googleAttemptNetwork)) return;
        googleAttemptNetwork = network;
        googleDownloadRunning = true;
        status.setText("Downloading Google handwriting model…");
        int generation = inkGeneration;
        DigitalInkRecognitionModel model = pendingGoogleModel;
        RemoteModelManager.getInstance().download(model, new DownloadConditions.Builder().build())
                .addOnSuccessListener(unused -> googleInkReady(model, generation))
                .addOnFailureListener(error -> googleInkUnavailable(generation));
    }

    private boolean currentInk(int generation) {
        return !closing && transcribe && generation == inkGeneration;
    }

    private void prepareMyScript(int generation) {
        if (!myScript.hasCertificate()) {
            status.setText("MyScript needs a certificate");
            return;
        }
        status.setText("Starting MyScript…");
        inkIo.execute(() -> {
            try {
                myScript.prepare();
                runOnUiThread(() -> {
                    if (!currentInk(generation)) return;
                    modelReady = true;
                    status.setText("MyScript handwriting ready");
                });
            } catch (Exception | LinkageError error) {
                runOnUiThread(() -> {
                    if (currentInk(generation)) status.setText("MyScript unavailable. Check certificate and internet.");
                });
            }
        });
    }

    private void googleInkReady(DigitalInkRecognitionModel model, int generation) {
        if (!currentInk(generation)) return;
        pendingGoogleModel = null;
        googleDownloadRunning = false;
        recognizer = DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build());
        modelReady = true;
        status.setText("Google handwriting ready");
    }

    private void googleInkUnavailable(int generation) {
        if (!currentInk(generation)) return;
        googleDownloadRunning = false;
        status.setText("Google model download failed. Reselect Google ML Kit to retry.");
    }

    @Override public void strokeFinished(Item item) {
        if (!transcribe || !modelReady || !"ink".equals(item.kind)) return;
        Page page = board.document.page();
        if (inkPage != page) pendingInk.clear();
        inkPage = page;
        pendingInk.add(item);
        handler.removeCallbacks(recognizeLater);
        handler.postDelayed(recognizeLater, 1100);
    }

    private void recognizeInk() {
        if (closing || !transcribe || !modelReady || pendingInk.isEmpty()) return;
        Page page = inkPage;
        ArrayList<Item> strokes = new ArrayList<>(pendingInk);
        pendingInk.clear();
        if (board.document.page() != page || !page.items.containsAll(strokes)) return;
        int generation = inkGeneration;
        int submittedRevision = revision;
        java.util.function.Consumer<String> recognized = text -> {
            if (!currentInk(generation) || submittedRevision != revision || text.isEmpty()
                    || board.document.page() != page || !page.items.containsAll(strokes)) return;
            replaceInk(page, strokes, text);
        };
        if (useMyScript) {
            ArrayList<List<PointF>> points = new ArrayList<>();
            for (Item item : strokes) points.add(new ArrayList<>(item.points));
            inkIo.execute(() -> {
                try {
                    String text = myScript.recognize(points);
                    runOnUiThread(() -> recognized.accept(text));
                } catch (Exception | LinkageError error) {
                    runOnUiThread(() -> inkFailed(generation, "MyScript could not convert this handwriting"));
                }
            });
        } else if (recognizer != null) {
            Ink.Builder ink = Ink.builder();
            for (Item item : strokes) {
                Ink.Stroke.Builder stroke = Ink.Stroke.builder();
                for (PointF point : item.points) stroke.addPoint(Ink.Point.create(point.x, point.y));
                ink.addStroke(stroke.build());
            }
            recognizer.recognize(ink.build()).addOnSuccessListener(result -> {
                if (!result.getCandidates().isEmpty()) recognized.accept(result.getCandidates().get(0).getText().trim());
            }).addOnFailureListener(error -> inkFailed(generation, "Google ML Kit could not convert this handwriting"));
        }
    }

    private void inkFailed(int generation, String message) {
        if (currentInk(generation)) status.setText(message);
    }

    private void replaceInk(Page page, ArrayList<Item> strokes, String text) {
        RectF bounds = BoardView.bounds(strokes.get(0));
        for (int i = 1; i < strokes.size(); i++) bounds.union(BoardView.bounds(strokes.get(i)));
        board.checkpoint();
        Item typed = new Item("text", strokes.get(0).color, Math.max(25, Math.min(65, bounds.height()*.85f)));
        typed.x = bounds.left;
        typed.y = bounds.top;
        typed.w = Math.max(125, Math.max(bounds.width()*1.5f, text.length()*typed.width*.66f));
        typed.h = typed.width*2;
        typed.text = text;
        page.items.removeAll(strokes);
        page.items.add(typed);
        board.changed();
    }

    private void timerDialog() {
        textPrompt("Countdown minutes", "5", value -> {
            try {
                int minutes = Integer.parseInt(value.trim());
                if (minutes < 1 || minutes > 180) { toast("Enter 1 to 180 minutes"); return; }
                if (timer != null) timer.cancel();
                timer = new CountDownTimer(minutes*60000L, 1000L) {
                    @Override public void onTick(long ms) {
                        long seconds = (ms + 999)/1000;
                        status.setText(String.format(Locale.ROOT, "Timer %02d:%02d", seconds/60, seconds%60));
                    }
                    @Override public void onFinish() { status.setText("Time is up"); toast("Time is up"); }
                }.start();
                status.setOnClickListener(v -> choices("Countdown", new String[]{"Stop timer", "Set a new timer"}, i -> {
                    if (i == 1) timerDialog();
                    else { timer.cancel(); status.setText(""); status.setOnClickListener(null); }
                }));
            } catch (NumberFormatException failure) { toast("Enter a number of minutes"); }
        });
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.isCtrlPressed()) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_Z: if (event.isShiftPressed()) board.redo(); else board.undo(); return true;
                case KeyEvent.KEYCODE_Y: board.redo(); return true;
                case KeyEvent.KEYCODE_S: createFile(SAVE, "application/octet-stream", "Simi-Board.simi"); return true;
                case KeyEvent.KEYCODE_O: pickFile(OPEN, "*/*"); return true;
                default: break;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void showFailure(String operation, Exception error) {
        runOnUiThread(() -> { if (!closing) toast(operation + " failed. " + error.getLocalizedMessage()); });
    }

    private void choices(String title, String[] items, java.util.function.IntConsumer action) {
        new AlertDialog.Builder(this).setTitle(title).setItems(items, (dialog, which) -> action.accept(which))
                .setNegativeButton("Cancel", null).show();
    }

    private void confirm(String title, Runnable action) {
        new AlertDialog.Builder(this).setTitle(title).setNegativeButton("Cancel", null)
                .setPositiveButton("Continue", (dialog, which) -> action.run()).show();
    }

    private void textPrompt(String title, String initial, java.util.function.Consumer<String> action) {
        LinearLayout panel = panel();
        EditText field = new EditText(this);
        field.setText(initial);
        field.setSelectAllOnFocus(true);
        field.setMaxLines(5);
        panel.addView(field);
        new AlertDialog.Builder(this).setTitle(title).setView(panel).setNegativeButton("Cancel", null)
                .setPositiveButton("Apply", (dialog, which) -> action.accept(field.getText().toString().trim())).show();
    }

    private void toggle(LinearLayout panel, String name, boolean checked, java.util.function.Consumer<Boolean> action) {
        Switch toggle = new Switch(this);
        toggle.setText(name);
        toggle.setTextColor(TEXT);
        toggle.setTextSize(15);
        toggle.setMinHeight(dp(45));
        toggle.setChecked(checked);
        toggle.setOnCheckedChangeListener((button, enabled) -> action.accept(enabled));
        panel.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
    }

    private LinearLayout column(int color) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(color);
        return layout;
    }

    private LinearLayout row(int color) {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setBackgroundColor(color);
        return layout;
    }

    private LinearLayout panel() {
        LinearLayout layout = column(WHITE);
        layout.setPadding(dp(22), dp(8), dp(22), dp(8));
        return layout;
    }

    private ScrollView scroll(View content) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        return scroll;
    }

    private TextView label(String name, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(name);
        text.setTextSize(size);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return text;
    }

    private TextView button(String name, boolean dark, Runnable action) {
        TextView button = label(name, 14, dark ? WHITE : TEXT, true);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setMinimumHeight(dp(44));
        button.setMinWidth(dp(41));
        button.setFocusable(true);
        button.setBackground(touch(dark ? FOREST : BASE, dark ? 0x55ffffff : 0x33177347));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private RippleDrawable touch(int color, int press) {
        return new RippleDrawable(ColorStateList.valueOf(press), round(color, 8, 0), round(WHITE, 8, 0));
    }

    private GradientDrawable round(int color, int radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (stroke != 0) drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private int dp(float value) { return Math.round(getResources().getDisplayMetrics().density*value); }

    private void toast(String message) {
        if (!isDestroyed()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onPause() {
        handler.removeCallbacks(storeLater);
        storeDraft();
        super.onPause();
    }

    @Override protected void onDestroy() {
        closing = true;
        handler.removeCallbacksAndMessages(null);
        if (localShare != null) localShare.close();
        resetInk();
        inkIo.execute(myScript::close);
        inkIo.shutdown();
        if (timer != null) timer.cancel();
        io.shutdown();
        super.onDestroy();
    }

    private final class ToolIcon extends android.graphics.drawable.Drawable {
        final String kind;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ToolIcon(String kind) { this.kind = kind; }
        @Override public int getIntrinsicWidth() { return dp(21); }
        @Override public int getIntrinsicHeight() { return dp(21); }
        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            canvas.save();
            canvas.translate(b.left, b.top);
            canvas.scale(b.width()/24f, b.height()/24f);
            paint.setColor(GREEN);
            paint.setStrokeWidth(1.8f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            Path path = new Path();
            if ("pen".equals(kind) || "marker".equals(kind)) {
                path.moveTo(4, 20); path.lineTo(5, 15); path.lineTo(16, 4);
                path.lineTo(20, 8); path.lineTo(9, 19); path.close();
                canvas.drawPath(path, paint);
                canvas.drawLine(14, 6, 18, 10, paint);
                if ("marker".equals(kind)) canvas.drawLine(11, 21, 20, 21, paint);
            } else if ("erase".equals(kind)) {
                path.moveTo(3, 15); path.lineTo(13, 4); path.lineTo(21, 12);
                path.lineTo(13, 20); path.lineTo(8, 20); path.close();
                canvas.drawPath(path, paint);
                canvas.drawLine(7, 11, 15, 19, paint);
            } else if ("select".equals(kind)) {
                paint.setPathEffect(new DashPathEffect(new float[]{2, 3}, 0));
                canvas.drawRoundRect(3, 3, 21, 21, 3, 3, paint);
                paint.setPathEffect(null);
            } else {
                canvas.drawLine(4, 12, 20, 12, paint);
                canvas.drawLine(12, 4, 12, 20, paint);
                for (int turn = 0; turn < 4; turn++) {
                    canvas.drawLine(9, 7, 12, 4, paint);
                    canvas.drawLine(12, 4, 15, 7, paint);
                    canvas.rotate(90, 12, 12);
                }
            }
            canvas.restore();
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
