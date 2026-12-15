package tech.simivalley.board;

import android.graphics.Bitmap;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

final class LocalShare implements AutoCloseable {
    private final ServerSocket server;
    private final File file;
    private final String route = "/" + UUID.randomUUID() + "/Simi-Board.pdf";
    private final AtomicBoolean open = new AtomicBoolean(true);
    private volatile Socket active;
    final String url;

    LocalShare(File file) throws IOException {
        this.file = file;
        InetAddress local = lanAddress();
        server = new ServerSocket();
        server.bind(new InetSocketAddress(local, 0));
        url = "http://" + local.getHostAddress() + ":" + server.getLocalPort() + route;
        Thread worker = new Thread(this::serve, "Simi Board PDF share");
        worker.setDaemon(true);
        worker.start();
    }

    private static InetAddress lanAddress() throws SocketException {
        InetAddress fallback = null;
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!network.isUp() || network.isLoopback() || network.isPointToPoint()) continue;
            for (InetAddress address : Collections.list(network.getInetAddresses())) {
                if (!(address instanceof Inet4Address) || !address.isSiteLocalAddress()) continue;
                if (network.getName().startsWith("wlan")) return address;
                if (fallback == null || network.getName().startsWith("eth")) fallback = address;
            }
        }
        if (fallback == null) throw new SocketException("Connect the board to Wi-Fi or Ethernet first");
        return fallback;
    }

    Bitmap qr() throws WriterException {
        int size = 360;
        BitMatrix bits = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, size, size);
        int[] pixels = new int[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) pixels[y * size + x] = bits.get(x, y) ? 0xff102b20 : 0xffffffff;
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
    }

    private void serve() {
        while (open.get()) {
            try (Socket socket = server.accept()) {
                active = socket;
                if (!open.get()) break;
                socket.setSoTimeout(5000);
                InputStream input = new BufferedInputStream(socket.getInputStream());
                String request = readLine(input, 2048);
                OutputStream output = new BufferedOutputStream(socket.getOutputStream());
                boolean head = request.startsWith("HEAD ");
                boolean found = request.startsWith("GET " + route + " HTTP/")
                        || request.startsWith("HEAD " + route + " HTTP/");
                String headers = found
                        ? "HTTP/1.1 200 OK\r\nContent-Type: application/pdf\r\nContent-Length: " + file.length()
                        + "\r\nContent-Disposition: attachment; filename=\"Simi-Board.pdf\"\r\n"
                        : "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n";
                output.write((headers + "Connection: close\r\nCache-Control: no-store\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                if (found && !head) {
                    try (InputStream pdf = new FileInputStream(file)) {
                        byte[] buffer = new byte[16384];
                        int count;
                        while ((count = pdf.read(buffer)) != -1) output.write(buffer, 0, count);
                    }
                }
                output.flush();
            } catch (IOException ignored) {
                if (server.isClosed()) break;
            } finally {
                active = null;
            }
        }
    }

    private String readLine(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int value;
        while (line.size() < limit && (value = input.read()) != -1 && value != '\n') {
            if (value != '\r') line.write(value);
        }
        return line.toString(StandardCharsets.US_ASCII.name());
    }

    @Override public void close() {
        open.set(false);
        try { server.close(); } catch (IOException ignored) { }
        try {
            Socket socket = active;
            if (socket != null) socket.close();
        } catch (IOException ignored) { }
    }
}
