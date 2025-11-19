package server;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import javax.swing.*;
import java.awt.*;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.*;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class ClientHandler extends Thread {
    private final Socket socket;
    private final String clientIP;
    private DataOutputStream out;
    private DataInputStream in;
    private volatile boolean running = false;

    private int[] previousPixels;
    private final int BLOCK_SIZE = 4;
    private final int blocksX, blocksY;
    private final BitSet dirtyBlocks;

    private final AtomicInteger framesSent = new AtomicInteger(0);
    private long lastFpsTime = System.nanoTime();
    private long lastFrameVersion = -1;
    private final AtomicInteger currentMouseButtons = new AtomicInteger(0);

    private ByteBuffer pixelBuffer;
    private RFBServer server;

    public ClientHandler(Socket socket, String clientIP,RFBServer server) {
        super("Client-" + clientIP);
        this.socket = socket;
        this.clientIP = clientIP;
        this.server = server;

        blocksX = (server.virtualWidth + BLOCK_SIZE - 1) / BLOCK_SIZE;
        blocksY = (server.virtualHeight + BLOCK_SIZE - 1) / BLOCK_SIZE;
        dirtyBlocks = new BitSet(blocksX * blocksY);

        previousPixels = new int[server.virtualWidth * server.virtualHeight];
        Arrays.fill(previousPixels, -1);

        pixelBuffer = ByteBuffer.allocate(server.virtualWidth * server.virtualHeight * 4);

        setPriority(Thread.MAX_PRIORITY - 1);
    }

    public void setServer(RFBServer server) {
        this.server = server;
    }

    public void sendChatMessage(byte[] msgBytes) {
        try {
            synchronized (out) {
                out.writeByte(102);
                out.writeInt(msgBytes.length);
                out.write(msgBytes);
                out.flush();
            }
        } catch (IOException e) {
            server.addLog("❌ Failed to send chat to " + clientIP);
        }
    }

    @Override
    public void run() {
        try {
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1024 * 1024));
            in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 32768));

            performHandshake();
            sendServerInit();
            running = true;

            server.addLog("✅ " + clientIP + " connected successfully");
            server.addChatMessage("System", "Client connected: " + clientIP, new Color(76, 175, 80));

            Thread inputThread = new Thread(this::handleInput, "Input-" + clientIP);
            inputThread.setPriority(Thread.MAX_PRIORITY);
            inputThread.setDaemon(true);
            inputThread.start();

            streamFrames();
        } catch (Exception e) {
            server.addLog("❌ " + clientIP + ": " + e.getMessage());
        } finally {
            cleanup();
        }
    }

    private void performHandshake() throws IOException {
        // 1. Send RFB version
        out.writeBytes("RFB 003.008\n");
        out.flush();

        // 2. Receive client version
        byte[] clientVersion = new byte[12];
        in.readFully(clientVersion);
        String clientVer = new String(clientVersion).trim();
        server.addLog("📡 " + clientIP + " - Client version: " + clientVer);

        // 3. Security handshake
        if (server.authEnabled) {
            // Offer VNC Authentication (type 2)
            out.writeByte(1); // Number of security types
            out.writeByte(2); // VNC Authentication
            out.flush();

            // Wait for client's choice
            int chosenSecurity = in.readByte() & 0xFF;

            if (chosenSecurity != 2) {
                sendSecurityResult(1, "Invalid security type");
                throw new IOException("Client chose wrong security type");
            }

            // Perform VNC Authentication
            if (!performVNCAuthentication()) {
                sendSecurityResult(1, "Authentication failed");
                throw new IOException("Authentication failed for " + clientIP);
            }

            // Send success
            sendSecurityResult(0, null);
            server.addLog("✅ " + clientIP + " authenticated successfully");

        } else {
            // No authentication (type 1)
            out.writeByte(1); // Number of security types
            out.writeByte(1); // None
            out.flush();

            in.readByte(); // Client's choice

            // Send security result
            out.writeInt(0); // Success
            out.flush();

            server.addLog("⚠️ " + clientIP + " connected without authentication");
        }

        // 4. ClientInit
        in.readByte();
    }

    private boolean performVNCAuthentication() throws IOException {
        // 1. Generate 16-byte random challenge
        byte[] challenge = new byte[16];
        SecureRandom random = new SecureRandom();
        random.nextBytes(challenge);

        // 2. Send challenge to client
        out.write(challenge);
        out.flush();

        server.addLog("🔑 Sent challenge to " + clientIP);

        // 3. Receive encrypted response from client
        byte[] response = new byte[16];
        in.readFully(response);

        // 4. Encrypt challenge with server password
        byte[] expectedResponse = encryptChallenge(challenge, server.serverPassword);

        // 5. Compare responses
        boolean authenticated = Arrays.equals(response, expectedResponse);

        if (!authenticated) {
            server.addLog("❌ " + clientIP + " - Wrong password!");
        }

        return authenticated;
    }

    private byte[] encryptChallenge(byte[] challenge, String password) {
        try {
            // Prepare password key (8 bytes, padded with nulls)
            byte[] key = new byte[8];
            byte[] passBytes = password.getBytes("UTF-8");
            System.arraycopy(passBytes, 0, key, 0, Math.min(passBytes.length, 8));

            // VNC uses bit-reversed DES keys
            for (int i = 0; i < 8; i++) {
                key[i] = reverseBits(key[i]);
            }

            // DES encryption
            SecretKeySpec secretKey = new SecretKeySpec(key, "DES");
            Cipher cipher = Cipher.getInstance("DES/ECB/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey);

            return cipher.doFinal(challenge);

        } catch (Exception e) {
            e.printStackTrace();
            return new byte[16];
        }
    }

    private byte reverseBits(byte b) {
        int result = 0;
        for (int i = 0; i < 8; i++) {
            result <<= 1;
            result |= (b & 1);
            b >>= 1;
        }
        return (byte) result;
    }

    private void sendSecurityResult(int result, String reason) throws IOException {
        out.writeInt(result); // 0 = OK, 1 = Failed

        if (result != 0 && reason != null) {
            // Send reason string
            byte[] reasonBytes = reason.getBytes("UTF-8");
            out.writeInt(reasonBytes.length);
            out.write(reasonBytes);
        }

        out.flush();
    }

    private void sendServerInit() throws IOException {
        out.writeShort(server.virtualWidth);
        out.writeShort(server.virtualHeight);

        out.writeByte(32);
        out.writeByte(24);
        out.writeByte(0);
        out.writeByte(1);
        out.writeShort(255);
        out.writeShort(255);
        out.writeShort(255);
        out.writeByte(16);
        out.writeByte(8);
        out.writeByte(0);
        out.write(new byte[3]);

        String name = "Secure VNC " + server.virtualWidth + "x" + server.virtualHeight;
        out.writeInt(name.length());
        out.writeBytes(name);
        out.flush();
    }

    private void streamFrames() {
        boolean firstFrame = true;
        long targetFrameTime = 8_333_333L;

        while (running && !socket.isClosed()) {
            try {
                long frameStart = System.nanoTime();
                long currentVersion = server.frameVersion.get();

                if (currentVersion != lastFrameVersion) {
                    if (firstFrame) {
                        sendFullFrameFast();
                        firstFrame = false;
                    } else {
                        sendDirtyRectanglesUltraFast();
                    }
                    lastFrameVersion = currentVersion;
                }

                long elapsed = System.nanoTime() - frameStart;
                long sleep = targetFrameTime - elapsed;

                if (sleep > 100_000) {
                    Thread.sleep(sleep / 1_000_000, (int)(sleep % 1_000_000));
                }

            } catch (Exception e) {
                if (running) break;
            }
        }
    }

    private void sendFullFrameFast() throws IOException {
        System.arraycopy(server.sharedPixels, 0, previousPixels, 0, server.sharedPixels.length);

        synchronized (out) {
            out.writeByte(0);
            out.writeByte(0);
            out.writeShort(1);

            out.writeShort(0);
            out.writeShort(0);
            out.writeShort(server.virtualWidth);
            out.writeShort(server.virtualHeight);
            out.writeInt(0);

            pixelBuffer.clear();
            for (int pixel : server.sharedPixels) {
                pixelBuffer.putInt(pixel);
            }
            out.write(pixelBuffer.array(), 0, server.sharedPixels.length * 4);
            out.flush();
        }

        updateFpsCounter();
    }

    private void sendDirtyRectanglesUltraFast() throws IOException {
        dirtyBlocks.clear();

        for (int by = 0; by < blocksY; by++) {
            for (int bx = 0; bx < blocksX; bx++) {
                if (isBlockDirty(bx, by)) {
                    dirtyBlocks.set(by * blocksX + bx);
                }
            }
        }

        if (dirtyBlocks.isEmpty()) return;

        List<Rectangle> rects = collectAndMergeRectangles();
        if (rects.isEmpty()) return;

        int numRects = Math.min(rects.size(), 200);

        synchronized (out) {
            out.writeByte(0);
            out.writeByte(0);
            out.writeShort(numRects);

            for (int i = 0; i < numRects; i++) {
                Rectangle r = rects.get(i);

                out.writeShort(r.x);
                out.writeShort(r.y);
                out.writeShort(r.width);
                out.writeShort(r.height);
                out.writeInt(0);

                pixelBuffer.clear();
                for (int row = r.y; row < r.y + r.height; row++) {
                    int offset = row * server.virtualWidth + r.x;
                    for (int col = 0; col < r.width; col++) {
                        int idx = offset + col;
                        if (idx < server.sharedPixels.length) {
                            int pixel = server.sharedPixels[idx];
                            pixelBuffer.putInt(pixel);
                            previousPixels[idx] = pixel;
                        }
                    }
                }

                int bytesToWrite = r.width * r.height * 4;
                out.write(pixelBuffer.array(), 0, bytesToWrite);
            }
            out.flush();
        }

        updateFpsCounter();
    }

    private boolean isBlockDirty(int bx, int by) {
        int startX = bx * BLOCK_SIZE;
        int startY = by * BLOCK_SIZE;
        int endX = Math.min(startX + BLOCK_SIZE, server.virtualWidth);
        int endY = Math.min(startY + BLOCK_SIZE, server.virtualHeight);

        for (int y = startY; y < endY; y++) {
            int offset = y * server.virtualWidth;
            for (int x = startX; x < endX; x++) {
                int idx = offset + x;
                if (idx < server.sharedPixels.length && server.sharedPixels[idx] != previousPixels[idx]) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<Rectangle> collectAndMergeRectangles() {
        List<Rectangle> rects = new ArrayList<>();

        for (int i = dirtyBlocks.nextSetBit(0); i >= 0; i = dirtyBlocks.nextSetBit(i + 1)) {
            int bx = i % blocksX;
            int by = i / blocksX;

            int x = bx * BLOCK_SIZE;
            int y = by * BLOCK_SIZE;
            int w = Math.min(BLOCK_SIZE, server.virtualWidth - x);
            int h = Math.min(BLOCK_SIZE, server.virtualHeight - y);

            Rectangle newRect = new Rectangle(x, y, w, h);

            boolean merged = false;
            for (int j = 0; j < rects.size(); j++) {
                Rectangle existing = rects.get(j);
                if (canMerge(existing, newRect)) {
                    rects.set(j, existing.union(newRect));
                    merged = true;
                    break;
                }
            }

            if (!merged) {
                rects.add(newRect);
            }
        }

        return rects;
    }

    private boolean canMerge(Rectangle r1, Rectangle r2) {
        int maxGap = BLOCK_SIZE * 2;

        return (r1.y == r2.y && r1.height == r2.height &&
                Math.abs((r1.x + r1.width) - r2.x) <= maxGap) ||
                (r1.x == r2.x && r1.width == r2.width &&
                        Math.abs((r1.y + r1.height) - r2.y) <= maxGap);
    }

    private void updateFpsCounter() {
        int count = framesSent.incrementAndGet();
        long now = System.nanoTime();
        long elapsed = now - lastFpsTime;

        if (elapsed >= 1_000_000_000L) {
            double fps = count / (elapsed / 1_000_000_000.0);
            SwingUtilities.invokeLater(() ->
                    server.fpsLabel.setText(String.format("FPS: %.0f", fps))
            );
            framesSent.set(0);
            lastFpsTime = now;
        }
    }

    private void handleInput() {
        try {
            while (running && !socket.isClosed()) {
                if (in.available() > 0) {
                    processClientMessage();
                } else {
                    Thread.yield();
                }
            }
        } catch (Exception e) {}
    }

    private void processClientMessage() throws IOException {
        int msgType = in.readByte() & 0xFF;

        switch (msgType) {
            case 0:
                in.skipBytes(19);
                break;
            case 2:
                in.skipBytes(1);
                int numEncodings = in.readShort() & 0xFFFF;
                in.skipBytes(numEncodings * 4);
                break;
            case 3:
                in.skipBytes(9);
                break;
            case 4:
                handleKeyEvent();
                break;
            case 5:
                handlePointerEvent();
                break;
            case 6:
                in.skipBytes(3);
                int len = in.readInt();
                if (len > 0 && len < 10000) in.skipBytes(len);
                break;
            case 100:
                handleFileTransfer();
                break;
            case 102:
                handleChatMessage();
                break;
        }
    }

    private void handleChatMessage() throws IOException {
        int msgLen = in.readInt();
        byte[] msgBytes = new byte[msgLen];
        in.readFully(msgBytes);
        String message = new String(msgBytes, "UTF-8");

        server.addChatMessage(clientIP, message, new Color(33, 150, 243));
    }

    private void handleFileTransfer() throws IOException {
        int fileNameLen = in.readInt();

        if (fileNameLen <= 0 || fileNameLen > 1024) {
            server.addLog("❌ Invalid file name length from " + clientIP);
            return;
        }

        byte[] fileNameBytes = new byte[fileNameLen];
        in.readFully(fileNameBytes);
        String fileName = new String(fileNameBytes, "UTF-8");

        long fileSize = in.readLong();

        if (fileSize <= 0 || fileSize > 100L * 1024 * 1024) {
            server.addLog("❌ Invalid file size from " + clientIP);
            return;
        }

        server.addLog("📥 Receiving file: " + fileName + " (" + (fileSize / 1024) + " KB) from " + clientIP);
        server.addChatMessage("System", "Receiving file: " + fileName + " from " + clientIP, new Color(255, 152, 0));

        File outputFile = new File(server.savePath, fileName);
        int counter = 1;
        String originalName = fileName;
        while (outputFile.exists()) {
            int dotIndex = originalName.lastIndexOf('.');
            if (dotIndex > 0) {
                String name = originalName.substring(0, dotIndex);
                String ext = originalName.substring(dotIndex);
                outputFile = new File(server.savePath, name + "_" + counter + ext);
            } else {
                outputFile = new File(server.savePath, originalName + "_" + counter);
            }
            counter++;
        }

        try (FileOutputStream fos = new FileOutputStream(outputFile)) {
            byte[] buffer = new byte[8192];
            long remaining = fileSize;
            long received = 0;

            while (remaining > 0) {
                int toRead = (int) Math.min(buffer.length, remaining);
                int read = in.read(buffer, 0, toRead);
                if (read == -1) {
                    server.addLog("❌ Connection lost while receiving file");
                    server.addChatMessage("System", "File transfer failed!", Color.RED);
                    outputFile.delete();
                    return;
                }
                fos.write(buffer, 0, read);
                remaining -= read;
                received += read;
            }

            fos.flush();
        }

        int fileCount = server.filesReceived.incrementAndGet();
        SwingUtilities.invokeLater(() -> server.filesLabel.setText("Files: " + fileCount));

        server.addLog("✅ File saved: " + outputFile.getName() + " (" + (fileSize / 1024) + " KB)");
        server.addChatMessage("System", "File received: " + outputFile.getName(), new Color(76, 175, 80));

        synchronized (out) {
            out.writeByte(101);
            out.flush();
        }
    }

    private void handleKeyEvent() throws IOException {
        boolean down = in.readByte() != 0;
        in.skipBytes(2);
        int rfbKey = in.readInt();

        server.inputExecutor.execute(() -> {
            try {
                int awtKey = translateRFBKeyToAWT(rfbKey);
                if (awtKey != 0) {
                    if (down) server.robot.keyPress(awtKey);
                    else server.robot.keyRelease(awtKey);
                }
            } catch (Exception e) {}
        });
    }

    private void handlePointerEvent() throws IOException {
        int buttonMask = in.readByte() & 0xFF;
        int x = in.readShort() & 0xFFFF;
        int y = in.readShort() & 0xFFFF;

        server.inputExecutor.execute(() -> {
            try {
                Point p = server.scaleMouseCoordinates(x, y);
                server.robot.mouseMove(p.x, p.y);

                int oldButtons = currentMouseButtons.get();
                int changed = oldButtons ^ buttonMask;

                if ((changed & 0x1) != 0) {
                    if ((buttonMask & 0x1) != 0) server.robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
                    else server.robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
                }
                if ((changed & 0x2) != 0) {
                    if ((buttonMask & 0x2) != 0) server.robot.mousePress(InputEvent.BUTTON2_DOWN_MASK);
                    else server.robot.mouseRelease(InputEvent.BUTTON2_DOWN_MASK);
                }
                if ((changed & 0x4) != 0) {
                    if ((buttonMask & 0x4) != 0) server.robot.mousePress(InputEvent.BUTTON3_DOWN_MASK);
                    else server.robot.mouseRelease(InputEvent.BUTTON3_DOWN_MASK);
                }

                if ((buttonMask & 0x8) != 0) server.robot.mouseWheel(-1);
                if ((buttonMask & 0x10) != 0) server.robot.mouseWheel(1);

                currentMouseButtons.set(buttonMask & 0x7);
            } catch (Exception e) {}
        });
    }

    private int translateRFBKeyToAWT(int rfbKey) {
        switch (rfbKey) {
            case 0xFF08: return KeyEvent.VK_BACK_SPACE;
            case 0xFF09: return KeyEvent.VK_TAB;
            case 0xFF0D: return KeyEvent.VK_ENTER;
            case 0xFF1B: return KeyEvent.VK_ESCAPE;
            case 0xFF50: return KeyEvent.VK_HOME;
            case 0xFF51: return KeyEvent.VK_LEFT;
            case 0xFF52: return KeyEvent.VK_UP;
            case 0xFF53: return KeyEvent.VK_RIGHT;
            case 0xFF54: return KeyEvent.VK_DOWN;
            case 0xFF55: return KeyEvent.VK_PAGE_UP;
            case 0xFF56: return KeyEvent.VK_PAGE_DOWN;
            case 0xFF57: return KeyEvent.VK_END;
            case 0xFF63: return KeyEvent.VK_INSERT;
            case 0xFFFF: return KeyEvent.VK_DELETE;
            case 0xFFE1: case 0xFFE2: return KeyEvent.VK_SHIFT;
            case 0xFFE3: case 0xFFE4: return KeyEvent.VK_CONTROL;
            case 0xFFE9: case 0xFFEA: return KeyEvent.VK_ALT;
            case 0xFFE7: case 0xFFE8: return KeyEvent.VK_META;
            case 0x0020: return KeyEvent.VK_SPACE;
            default:
                if (rfbKey >= 0xFFBE && rfbKey <= 0xFFC9) return KeyEvent.VK_F1 + (rfbKey - 0xFFBE);
                if (rfbKey >= 'a' && rfbKey <= 'z') return KeyEvent.VK_A + (rfbKey - 'a');
                if (rfbKey >= 'A' && rfbKey <= 'Z') return KeyEvent.VK_A + (rfbKey - 'A');
                if (rfbKey >= '0' && rfbKey <= '9') return KeyEvent.VK_0 + (rfbKey - '0');
                return 0;
        }
    }

    public void cleanup() {
        running = false;

        int count = server.activeClients.decrementAndGet();
        SwingUtilities.invokeLater(() -> server.clientsLabel.setText("Clients: " + count));

        server.clients.remove(this);

        try {
            if (socket != null) socket.close();
        } catch (Exception e) {}

        server.addLog("❌ Disconnected: " + clientIP);
        server.addChatMessage("System", "Client disconnected: " + clientIP, Color.RED);
    }
}