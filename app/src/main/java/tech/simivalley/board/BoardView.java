package tech.simivalley.board;

import android.content.Context;
import android.graphics.*;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import static tech.simivalley.board.BoardDocument.*;

final class BoardView extends View {
    interface Listener {
        void changed();
        void strokeFinished(Item item);
        void selectionChanged(boolean selected);
    }

    private static final int GREEN = 0xff177347;
    private static final int INK = 0xff162d24;
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    final SparseArray<Item> drawing = new SparseArray<>();
    final Set<Item> selected = Collections.newSetFromMap(new IdentityHashMap<>());
    final ArrayDeque<BoardDocument> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    final ScaleGestureDetector scaling;
    BoardDocument document = new BoardDocument();
    Listener listener;
    String tool = "pen";
    int ink = INK;
    float thickness = 7;
    float zoom = 1, offsetX, offsetY;
    boolean smooth = true, multi, stylusOnly, palmReject, smartShape;
    boolean moving, erasing, pinching, selecting;
    BoardDocument gestureStart;
    final RectF selectionBox = new RectF();
    PointF selectionStart, last, panAnchor;
    int primaryId = -1;

    BoardView(Context context) {
        super(context);
        setContentDescription("Whiteboard drawing canvas");
        scaling = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                zoomAt(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }
        });
        scaling.setQuickScaleEnabled(false);
        scaling.setStylusScaleEnabled(false);
    }

    void checkpoint() { addHistory(document.copy()); }

    private void addHistory(BoardDocument before) {
        undo.push(before);
        if (undo.size() > 32) undo.removeLast();
        redo.clear();
    }

    void changed() {
        invalidate();
        if (listener != null) listener.changed();
    }

    void setTool(String value) {
        tool = value;
        if (!"select".equals(value)) clearSelection();
        invalidate();
    }

    void clearSelection() {
        if (selected.isEmpty()) return;
        selected.clear();
        if (listener != null) listener.selectionChanged(false);
        invalidate();
    }

    void undo() {
        if (undo.isEmpty()) return;
        redo.push(document);
        document = undo.pop();
        clearSelection();
        changed();
    }

    void redo() {
        if (redo.isEmpty()) return;
        undo.push(document);
        document = redo.pop();
        clearSelection();
        changed();
    }

    void open(BoardDocument board) {
        checkpoint();
        document = board;
        clearSelection();
        resetView();
        changed();
    }

    void resetView() { zoom = 1; offsetX = offsetY = 0; invalidate(); }

    float scale() { return Math.min(getWidth() / (float) WIDTH, getHeight() / (float) HEIGHT) * zoom; }
    float left() { return (getWidth() - WIDTH * scale()) / 2 + offsetX; }
    float top() { return (getHeight() - HEIGHT * scale()) / 2 + offsetY; }

    void zoomAt(float factor, float screenX, float screenY) {
        if (scale() <= 0) return;
        PointF anchor = point(screenX, screenY);
        zoom = Math.max(.65f, Math.min(5f, zoom * factor));
        offsetX += screenX - left() - anchor.x * scale();
        offsetY += screenY - top() - anchor.y * scale();
        constrainPan();
        invalidate();
    }

    void constrainPan() {
        float limitX = Math.max(0, (WIDTH * scale() + getWidth()) / 2 - 70);
        float limitY = Math.max(0, (HEIGHT * scale() + getHeight()) / 2 - 70);
        offsetX = Math.max(-limitX, Math.min(limitX, offsetX));
        offsetY = Math.max(-limitY, Math.min(limitY, offsetY));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(0xffe8efe9);
        canvas.save();
        canvas.translate(left(), top());
        canvas.scale(scale(), scale());
        canvas.clipRect(0, 0, WIDTH, HEIGHT);
        renderPage(canvas, document.page());
        for (int i = 0; i < drawing.size(); i++) renderItem(canvas, drawing.valueAt(i));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.5f);
        paint.setColor(GREEN);
        paint.setPathEffect(new DashPathEffect(new float[]{9, 6}, 0));
        for (Item item : selected) {
            RectF bounds = bounds(item);
            bounds.inset(-9, -9);
            canvas.drawRect(bounds, paint);
        }
        if (selecting) canvas.drawRect(selectionBox, paint);
        paint.setPathEffect(null);
        if (erasing && last != null) canvas.drawCircle(last.x, last.y, eraserRadius(), paint);
        canvas.restore();
    }

    void renderPage(Canvas canvas, Page page) {
        canvas.drawColor(page.paper);
        if (page.background != null) {
            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawBitmap(page.background, null, new RectF(0, 0, WIDTH, HEIGHT), paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.luminance(page.paper) < .35f ? 0x447bc298 : 0x22365e48);
        paint.setStrokeWidth(1.2f);
        switch (page.grid) {
            case 1:
                for (int x = 0; x < WIDTH; x += 40) canvas.drawLine(x, 0, x, HEIGHT, paint);
                for (int y = 0; y < HEIGHT; y += 40) canvas.drawLine(0, y, WIDTH, y, paint);
                break;
            case 2:
                for (int y = 40; y < HEIGHT; y += 40) canvas.drawLine(0, y, WIDTH, y, paint);
                break;
            case 3:
                for (int x = 20; x < WIDTH; x += 28) {
                    for (int y = 20; y < HEIGHT; y += 28) canvas.drawCircle(x, y, 1.5f, paint);
                }
                break;
            case 4:
                for (int y = 40; y < HEIGHT; y += 112) {
                    for (int line = 0; line < 5; line++) {
                        canvas.drawLine(0, y + line * 12, WIDTH, y + line * 12, paint);
                    }
                }
                break;
            default:
                break;
        }
        for (Item item : page.items) renderItem(canvas, item);
    }

    private void renderItem(Canvas canvas, Item item) {
        paint.setColor(item.color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(item.width);
        RectF box = new RectF(item.x, item.y, item.x + item.w, item.y + item.h);
        if (item.kind.equals("ink") || item.kind.equals("marker") || item.kind.equals("pencil")) {
            if (item.points.isEmpty()) return;
            if (item.kind.equals("marker")) paint.setAlpha(90);
            if (item.kind.equals("pencil")) paint.setAlpha(170);
            PointF start = item.points.get(0);
            if (item.points.size() == 1) {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(start.x, start.y, item.width / 2, paint);
                return;
            }
            Path path = new Path();
            path.moveTo(start.x, start.y);
            for (int i = 1; i < item.points.size(); i++) {
                PointF a = item.points.get(i - 1), b = item.points.get(i);
                if (item.smooth) path.quadTo(a.x, a.y, (a.x + b.x) / 2, (a.y + b.y) / 2);
                else path.lineTo(b.x, b.y);
            }
            PointF end = item.points.get(item.points.size() - 1);
            path.lineTo(end.x, end.y);
            canvas.drawPath(path, paint);
            return;
        }
        switch (item.kind) {
            case "rectangle": canvas.drawRect(box, paint); break;
            case "circle": case "ellipse": canvas.drawOval(box, paint); break;
            case "star":
                Path star = new Path();
                for (int i = 0; i < 10; i++) {
                    double angle = i * Math.PI / 5 - Math.PI / 2;
                    float radius = i % 2 == 0 ? .5f : .21f;
                    float x = box.centerX() + (float)Math.cos(angle)*box.width()*radius;
                    float y = box.centerY() + (float)Math.sin(angle)*box.height()*radius;
                    if (i == 0) star.moveTo(x, y);
                    else star.lineTo(x, y);
                }
                star.close();
                canvas.drawPath(star, paint);
                break;
            case "line": case "arrow":
                float x2 = item.x + item.w, y2 = item.y + item.h;
                canvas.drawLine(item.x, item.y, x2, y2, paint);
                if (item.kind.equals("arrow")) {
                    double angle = Math.atan2(item.h, item.w);
                    for (double delta : new double[]{-.48, .48}) {
                        canvas.drawLine(x2, y2, x2 - 35 * (float) Math.cos(angle + delta),
                                y2 - 35 * (float) Math.sin(angle + delta), paint);
                    }
                }
                break;
            case "triangle": case "diamond":
                Path polygon = new Path();
                polygon.moveTo(box.centerX(), box.top);
                if (item.kind.equals("triangle")) {
                    polygon.lineTo(box.right, box.bottom);
                    polygon.lineTo(box.left, box.bottom);
                } else {
                    polygon.lineTo(box.right, box.centerY());
                    polygon.lineTo(box.centerX(), box.bottom);
                    polygon.lineTo(box.left, box.centerY());
                }
                polygon.close();
                canvas.drawPath(polygon, paint);
                break;
            case "image":
                if (item.image != null) {
                    paint.setColor(Color.WHITE);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawBitmap(item.image, null, box, paint);
                }
                break;
            case "table": case "partition":
                drawTable(canvas, item, box);
                break;
            case "axes":
                canvas.drawLine(box.left, box.centerY(), box.right, box.centerY(), paint);
                canvas.drawLine(box.centerX(), box.top, box.centerX(), box.bottom, paint);
                for (int i = -4; i <= 4; i++) {
                    float x = box.centerX() + i * box.width() / 10;
                    float y = box.centerY() + i * box.height() / 10;
                    canvas.drawLine(x, box.centerY() - 7, x, box.centerY() + 7, paint);
                    canvas.drawLine(box.centerX() - 7, y, box.centerX() + 7, y, paint);
                }
                break;
            case "ruler":
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xffdbeee0);
                canvas.drawRoundRect(box, 10, 10, paint);
                paint.setColor(INK);
                paint.setStrokeWidth(2);
                for (int i = 0; i <= 20; i++) {
                    float x = box.left + 18 + (box.width() - 36) * i / 20;
                    canvas.drawLine(x, box.top, x, box.top + (i % 5 == 0 ? 26 : 14), paint);
                    if (i % 5 == 0) drawText(canvas, String.valueOf(i), x - 8, box.top + 30, 40, 19, INK);
                }
                break;
            case "protractor":
                canvas.drawArc(box.left, box.top, box.right, box.top + box.height()*2, 180, 180, false, paint);
                canvas.drawLine(box.left, box.bottom, box.right, box.bottom, paint);
                for (int angle = 0; angle <= 180; angle += 5) {
                    float dx = (float)Math.cos(Math.toRadians(angle));
                    float dy = (float)Math.sin(Math.toRadians(angle));
                    float r = angle % 15 == 0 ? .89f : .95f;
                    canvas.drawLine(box.centerX()+dx*box.width()/2, box.bottom-dy*box.height(),
                            box.centerX()+dx*box.width()*r/2, box.bottom-dy*box.height()*r, paint);
                    if (angle % 30 == 0) drawText(canvas, angle + "°",
                            box.centerX()+dx*box.width()*.39f-11, box.bottom-dy*box.height()*.79f-17, 45, 17, INK);
                }
                break;
            case "chart":
                drawChart(canvas, item, box);
                break;
            case "mindmap":
                canvas.drawLine(box.centerX(), box.top + 55, box.centerX(), box.centerY(), paint);
                canvas.drawLine(box.left + 65, box.centerY(), box.right - 65, box.centerY(), paint);
                canvas.drawLine(box.left + 65, box.centerY(), box.left + 65, box.bottom - 28, paint);
                canvas.drawLine(box.right - 65, box.centerY(), box.right - 65, box.bottom - 28, paint);
                node(canvas, item.text, box.centerX(), box.top + 26);
                node(canvas, "Branch 1", box.left + 65, box.bottom - 28);
                node(canvas, "Branch 2", box.right - 65, box.bottom - 28);
                break;
            case "note":
                paint.setColor(item.color);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(box, 13, 13, paint);
                drawText(canvas, item.text, box.left + 16, box.top + 15,
                        Math.max(1, box.width() - 32), item.width, INK);
                break;
            case "text":
                drawText(canvas, item.text, box.left, box.top, box.width(), item.width, item.color);
                break;
            default:
                break;
        }
    }

    private void drawChart(Canvas canvas, Item item, RectF box) {
        String[] data = item.text.split(",");
        float[] values = new float[Math.min(12, data.length)];
        float peak = 1;
        for (int i = 0; i < values.length; i++) {
            try {
                values[i] = Float.parseFloat(data[i].trim());
                if (!Float.isFinite(values[i]) || values[i] < 0) values[i] = 0;
            } catch (NumberFormatException invalid) { values[i] = 0; }
            peak = Math.max(peak, values[i]);
        }
        canvas.drawLine(box.left, box.bottom, box.right, box.bottom, paint);
        canvas.drawLine(box.left, box.top, box.left, box.bottom, paint);
        paint.setStyle(Paint.Style.FILL);
        float space = box.width() / (values.length + .5f);
        for (int i = 0; i < values.length; i++) {
            float x = box.left + space * (i + .3f);
            float y = box.bottom - (box.height() - 30) * values[i] / peak;
            canvas.drawRect(x, y, x + space*.56f, box.bottom, paint);
            drawText(canvas, data[i].trim(), x, y - 25, space, 19, INK);
        }
    }

    private void node(Canvas canvas, String text, float x, float y) {
        paint.setColor(0xffdcefe2);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(x - 66, y - 23, x + 66, y + 23, 12, 12, paint);
        drawText(canvas, text, x - 56, y - 12, 116, 18, INK);
    }

    private void drawTable(Canvas canvas, Item item, RectF box) {
        String[] parts = item.text.split("\\|", -1);
        int rows = gridSize(parts, 0), columns = gridSize(parts, 1);
        canvas.drawRect(box, paint);
        for (int i = 1; i < rows; i++) {
            float y = box.top + box.height() * i / rows;
            canvas.drawLine(box.left, y, box.right, y, paint);
        }
        for (int i = 1; i < columns; i++) {
            float x = box.left + box.width() * i / columns;
            canvas.drawLine(x, box.top, x, box.bottom, paint);
        }
        int capacity = rows * columns;
        for (int i = 2; i < parts.length && i - 2 < capacity; i++) {
            int cell = i - 2;
            float cw = box.width() / columns, ch = box.height() / rows;
            float x = box.left + cw * (cell % columns), y = box.top + ch * (cell / columns);
            canvas.save();
            canvas.clipRect(x, y, x + cw, y + ch);
            drawText(canvas, parts[i], x + 10, y + 8, cw - 20, 23, item.color);
            canvas.restore();
        }
    }

    private int gridSize(String[] values, int index) {
        if (index >= values.length) return 2;
        try { return Math.max(1, Math.min(12, Integer.parseInt(values[index]))); }
        catch (NumberFormatException invalid) { return 2; }
    }

    private void drawText(Canvas canvas, String text, float x, float y, float width, float size, int color) {
        textPaint.setColor(color);
        textPaint.setTextSize(size);
        StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), textPaint,
                Math.max(1, (int) width)).setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
        canvas.save();
        canvas.translate(x, y);
        layout.draw(canvas);
        canvas.restore();
    }

    static RectF bounds(Item item) {
        if (item.points.isEmpty()) {
            return new RectF(Math.min(item.x, item.x + item.w), Math.min(item.y, item.y + item.h),
                    Math.max(item.x, item.x + item.w) + 1, Math.max(item.y, item.y + item.h) + 1);
        }
        PointF first = item.points.get(0);
        RectF bounds = new RectF(first.x, first.y, first.x + 1, first.y + 1);
        for (PointF point : item.points) bounds.union(point.x, point.y);
        bounds.inset(-item.width / 2, -item.width / 2);
        return bounds;
    }

    private PointF point(float x, float y) { return new PointF((x-left()) / scale(), (y-top()) / scale()); }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (scale() <= 0) return false;
        int action = event.getActionMasked(), index = event.getActionIndex();
        if (action == MotionEvent.ACTION_DOWN) {
            pinching = false;
            primaryId = event.getPointerId(index);
        }
        if (!multi && !stylusOnly) {
            if (action == MotionEvent.ACTION_POINTER_DOWN && !pinching) {
                boolean fingers = true;
                for (int i = 0; i < event.getPointerCount(); i++) {
                    fingers &= event.getToolType(i) == MotionEvent.TOOL_TYPE_FINGER && !isPalm(event, i);
                }
                if (fingers) {
                    finishGesture(false);
                    pinching = true;
                    panAnchor = null;
                }
            }
            if (pinching) {
                scaling.onTouchEvent(event);
                if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() >= 2) {
                    float x = (event.getX(0) + event.getX(1)) / 2, y = (event.getY(0) + event.getY(1)) / 2;
                    if (panAnchor != null) {
                        offsetX += x - panAnchor.x;
                        offsetY += y - panAnchor.y;
                        constrainPan();
                        invalidate();
                    }
                    panAnchor = new PointF(x, y);
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) pinching = false;
                return true;
            }
        }
        switch (action) {
            case MotionEvent.ACTION_DOWN: case MotionEvent.ACTION_POINTER_DOWN:
                begin(event, index);
                break;
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < event.getPointerCount(); i++) move(event, i);
                break;
            case MotionEvent.ACTION_POINTER_UP: case MotionEvent.ACTION_UP:
                move(event, index);
                finishStroke(event.getPointerId(index));
                if (action == MotionEvent.ACTION_UP) {
                    finishGesture(true);
                    performClick();
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                finishGesture(false);
                break;
            default:
                break;
        }
        invalidate();
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    private boolean isPalm(MotionEvent event, int index) {
        return palmReject && event.getTouchMajor(index) > 65 * getResources().getDisplayMetrics().density;
    }

    private void begin(MotionEvent event, int index) {
        int id = event.getPointerId(index), type = event.getToolType(index);
        if (!multi && id != primaryId) return;
        PointF p = point(event.getX(index), event.getY(index));
        boolean finger = type == MotionEvent.TOOL_TYPE_FINGER;
        if (finger && isPalm(event, index)) return;
        if (id == primaryId && "pan".equals(tool)) {
            panAnchor = new PointF(event.getX(index), event.getY(index));
        } else if (id == primaryId && ("select".equals(tool) || (stylusOnly && finger))) {
            last = p;
            Item hit = findItem(p);
            if (hit != null) {
                if (!selected.contains(hit)) {
                    selected.clear();
                    selected.add(hit);
                }
                if (listener != null) listener.selectionChanged(true);
                moving = true;
            } else {
                clearSelection();
                selecting = true;
                selectionStart = p;
                selectionBox.set(p.x, p.y, p.x, p.y);
            }
        } else if (id == primaryId && ("erase".equals(tool) || type == MotionEvent.TOOL_TYPE_ERASER)) {
            erasing = true;
            last = p;
            erase(p);
        } else if (!"erase".equals(tool) && !"select".equals(tool) && !"pan".equals(tool)
                && (!stylusOnly || !finger)) {
            String kind = "pen".equals(tool) ? "ink" : tool;
            Item stroke = new Item(kind, ink, "marker".equals(tool) ? thickness * 3 : thickness);
            stroke.smooth = smooth;
            stroke.points.add(p);
            drawing.put(id, stroke);
        }
    }

    private void move(MotionEvent event, int index) {
        int id = event.getPointerId(index);
        PointF p = point(event.getX(index), event.getY(index));
        Item stroke = drawing.get(id);
        if (stroke != null) {
            for (int i = 0; i < event.getHistorySize(); i++) {
                append(stroke, point(event.getHistoricalX(index, i), event.getHistoricalY(index, i)));
            }
            append(stroke, p);
        }
        if (id != primaryId) return;
        if (panAnchor != null && "pan".equals(tool)) {
            offsetX += event.getX(index) - panAnchor.x;
            offsetY += event.getY(index) - panAnchor.y;
            panAnchor.set(event.getX(index), event.getY(index));
            constrainPan();
        } else if (moving) {
            float dx = p.x - last.x, dy = p.y - last.y;
            if (dx != 0 || dy != 0) {
                beginEdit();
                for (Item item : selected) translate(item, dx, dy);
            }
            last = p;
        } else if (selecting) {
            selectionBox.set(Math.min(selectionStart.x, p.x), Math.min(selectionStart.y, p.y),
                    Math.max(selectionStart.x, p.x), Math.max(selectionStart.y, p.y));
        } else if (erasing) {
            float distance = PointF.length(p.x - last.x, p.y - last.y);
            int steps = Math.min(256, Math.max(1, (int) Math.ceil(distance / (eraserRadius() / 2))));
            for (int i = 1; i <= steps; i++) {
                erase(new PointF(last.x + (p.x - last.x) * i / steps, last.y + (p.y - last.y) * i / steps));
            }
            last = p;
        }
    }

    private void append(Item stroke, PointF p) {
        PointF end = stroke.points.get(stroke.points.size() - 1);
        if (PointF.length(p.x - end.x, p.y - end.y) < 1.4f) return;
        stroke.points.add(p);
    }

    private void beginEdit() {
        if (gestureStart == null) gestureStart = document.copy();
    }

    private void finishStroke(int id) {
        Item stroke = drawing.get(id);
        if (stroke == null) return;
        drawing.remove(id);
        beginEdit();
        Item result = smartShape && stroke.kind.equals("ink") ? recognizeShape(stroke) : stroke;
        document.page().items.add(result);
        if (listener != null) listener.strokeFinished(result);
    }

    private void finishGesture(boolean commit) {
        if (commit && selecting && selectionBox.width() > 3 && selectionBox.height() > 3) {
            for (Item item : document.page().items) {
                if (RectF.intersects(selectionBox, bounds(item))) selected.add(item);
            }
            if (listener != null) listener.selectionChanged(!selected.isEmpty());
        }
        if (gestureStart != null) {
            if (commit) addHistory(gestureStart);
            else {
                document = gestureStart;
                clearSelection();
            }
            gestureStart = null;
            changed();
        }
        moving = selecting = erasing = false;
        last = panAnchor = null;
        drawing.clear();
    }

    private Item findItem(PointF point) {
        ArrayList<Item> items = document.page().items;
        for (int i = items.size() - 1; i >= 0; i--) {
            Item item = items.get(i);
            RectF region = bounds(item);
            region.inset(-14, -14);
            if (region.contains(point.x, point.y)) return item;
        }
        return null;
    }

    static void translate(Item item, float dx, float dy) {
        item.x += dx;
        item.y += dy;
        for (int i = 0; i < item.points.size(); i++) {
            PointF p = item.points.get(i);
            item.points.set(i, new PointF(p.x + dx, p.y + dy));
        }
    }

    private float eraserRadius() { return Math.max(13, thickness * 3); }

    private void erase(PointF center) {
        ArrayList<Item> items = document.page().items;
        for (int i = items.size() - 1; i >= 0; i--) {
            Item item = items.get(i);
            float radius = eraserRadius() + item.width / 2;
            RectF region = bounds(item);
            region.inset(-radius, -radius);
            if (!region.contains(center.x, center.y)) continue;
            if (item.points.isEmpty()) {
                beginEdit();
                items.remove(i);
                continue;
            }
            ArrayList<PointF> sampled = new ArrayList<>();
            sampled.add(item.points.get(0));
            for (int j = 1; j < item.points.size(); j++) {
                PointF a = item.points.get(j - 1), b = item.points.get(j);
                float distance = PointF.length(b.x - a.x, b.y - a.y);
                if (distance > 8 && segmentDistance(center, a, b) <= radius) {
                    int steps = Math.min(256, (int) Math.ceil(distance / 7));
                    for (int k = 1; k < steps; k++) {
                        sampled.add(new PointF(a.x + (b.x-a.x)*k/steps, a.y + (b.y-a.y)*k/steps));
                    }
                }
                sampled.add(b);
            }
            ArrayList<Item> fragments = new ArrayList<>();
            Item fragment = null;
            boolean touched = false;
            for (PointF point : sampled) {
                if (PointF.length(point.x - center.x, point.y - center.y) <= radius) {
                    touched = true;
                    fragment = null;
                } else {
                    if (fragment == null) {
                        fragment = new Item(item.kind, item.color, item.width);
                        fragment.smooth = item.smooth;
                        fragments.add(fragment);
                    }
                    fragment.points.add(point);
                }
            }
            if (touched) {
                beginEdit();
                items.remove(i);
                items.addAll(i, fragments);
            }
        }
    }

    private static float segmentDistance(PointF p, PointF a, PointF b) {
        float dx = b.x-a.x, dy = b.y-a.y;
        float length = dx*dx + dy*dy;
        float t = length == 0 ? 0 : Math.max(0, Math.min(1, ((p.x-a.x)*dx + (p.y-a.y)*dy)/length));
        return PointF.length(p.x - a.x - t*dx, p.y - a.y - t*dy);
    }

    private static Item recognizeShape(Item stroke) {
        if (stroke.points.size() < 5) return stroke;
        RectF box = bounds(stroke);
        PointF first = stroke.points.get(0), last = stroke.points.get(stroke.points.size() - 1);
        float span = Math.max(box.width(), box.height());
        if (span < 45) return stroke;
        float endDistance = PointF.length(first.x - last.x, first.y - last.y);
        if (endDistance > span * .65f) {
            for (PointF p : stroke.points) {
                if (segmentDistance(p, first, last) > span * .07f) return stroke;
            }
            Item line = new Item("line", stroke.color, stroke.width);
            line.x = first.x; line.y = first.y; line.w = last.x-first.x; line.h = last.y-first.y;
            return line;
        }
        if (endDistance > span * .22f || Math.min(box.width(), box.height()) < 30) return stroke;
        int perimeter = 0;
        double ellipseError = 0;
        int corners = 0;
        for (PointF p : stroke.points) {
            float x = Math.abs((p.x - box.centerX()) / (box.width()/2));
            float y = Math.abs((p.y - box.centerY()) / (box.height()/2));
            if (Math.max(x, y) > .82f) perimeter++;
            ellipseError += Math.abs(Math.hypot(x, y)-1);
            if (x > .75f && y > .75f) corners |= 1 << ((p.x > box.centerX() ? 1 : 0) + (p.y > box.centerY() ? 2 : 0));
        }
        String type;
        if (corners == 15 && perimeter >= stroke.points.size() * .70f) type = "rectangle";
        else if (ellipseError / stroke.points.size() < .18) type = "ellipse";
        else return stroke;
        Item shape = new Item(type, stroke.color, stroke.width);
        shape.x = box.left; shape.y = box.top; shape.w = box.width(); shape.h = box.height();
        return shape;
    }
}
