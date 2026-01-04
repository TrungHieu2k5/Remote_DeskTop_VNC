package client;

import utils.ClipboardManager;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.Timer;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.awt.image.VolatileImage;
import java.io.*;
import java.net.Socket;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class RFBClient extends JFrame {
    private Socket socket;
    private DataInputStream in;
    DataOutputStream out;
    BufferedImage screenImage;
    VolatileImage volatileImage;
    ClientCanvas canvas;

    private ClipboardManager clipboardManager;
    private javax.swing.Timer clipboardSyncTimer;

    private JTextField serverField, portField;
    private JButton connectButton, disconnectButton, sendFileButton;
    private JLabel statusLabel, fpsLabel, latencyLabel, zoomLabel, transferLabel;
    JComboBox<String> viewModeComboBox;
    JSlider zoomSlider;

    private JCheckBox syncClipboardCheckBox;
    private JCheckBox lockServerInputCheckBox;

    private JTextArea chatArea;
    private JTextField chatInput;
    private JButton sendChatButton;
    private JPanel chatPanel;

    public volatile boolean connected = false;
    int serverWidth = 1280;
    int serverHeight = 720;

    private final AtomicInteger frameCount = new AtomicInteger(0);
    private long lastFpsTime = System.nanoTime();

    final ConcurrentLinkedQueue<InputCommand> inputQueue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean inputThreadRunning = new AtomicBoolean(false);

    volatile boolean frameReady = false;

    private static final String VIEW_FIT_WINDOW = "Fit Window";
    private static final String VIEW_ACTUAL_SIZE = "Actual Size";
    static final String VIEW_CUSTOM_ZOOM = "Custom Zoom";
    String currentViewMode = VIEW_FIT_WINDOW;

    double zoomLevel = 1.0;
    private double fitZoomLevel = 1.0;

    private javax.swing.Timer renderTimer;
    private final AtomicBoolean rendering = new AtomicBoolean(false);
    final AtomicBoolean fileTransferInProgress = new AtomicBoolean(false);

    public RFBClient() {
        clipboardManager = new ClipboardManager();
        initializeUI();
        startContinuousRendering();
    }

    private void startContinuousRendering() {
        renderTimer = new javax.swing.Timer(15, e -> {
            if (frameReady && !rendering.getAndSet(true)) {
                canvas.paintImmediately(0, 0, canvas.getWidth(), canvas.getHeight());
                rendering.set(false);
            }
        });
        renderTimer.start();
    }

    private void initializeUI() {
        setTitle("RFB Client - High Performance JPEG");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLayout(new BorderLayout(5, 5));

        Dimension dm = Toolkit.getDefaultToolkit().getScreenSize();
        int screenWidth = dm.width;
        int screenHeight = dm.height;

        JPanel topMainPanel = new JPanel();
        topMainPanel.setLayout(new BoxLayout(topMainPanel, BoxLayout.Y_AXIS));
        topMainPanel.setBackground(new Color(245, 245, 245));
        topMainPanel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        // HÀNG 1: Connection
        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        row1.add(new JLabel("Server:"));
        serverField = new JTextField("localhost", 12);
        row1.add(serverField);
        row1.add(new JLabel("Port:"));
        portField = new JTextField("5900", 5);
        row1.add(portField);

        connectButton = createStyledButton("▶ CONNECT", new Color(76, 175, 80));
        connectButton.addActionListener(e -> connectToServer());
        row1.add(connectButton);

        disconnectButton = createStyledButton("⬛ STOP", new Color(244, 67, 54));
        disconnectButton.setEnabled(false);
        disconnectButton.addActionListener(e -> disconnect());
        row1.add(disconnectButton);

        sendFileButton = createStyledButton("📤 SEND FILE", new Color(33, 150, 243));
        sendFileButton.setEnabled(false);
        sendFileButton.addActionListener(e -> selectAndSendFile());
        row1.add(sendFileButton);

        statusLabel = new JLabel("⚫ OFFLINE");
        statusLabel.setForeground(Color.RED);
        statusLabel.setFont(new Font("Arial", Font.BOLD, 11));
        row1.add(statusLabel);
        fpsLabel = new JLabel("FPS: 0");
        row1.add(fpsLabel);
        latencyLabel = new JLabel("Latency: 0ms");
        row1.add(latencyLabel);
        transferLabel = new JLabel("");
        transferLabel.setForeground(new Color(255, 140, 0));
        row1.add(transferLabel);

        // HÀNG 2: View Controls
        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        row2.add(new JLabel("View:"));
        viewModeComboBox = new JComboBox<>(new String[]{VIEW_FIT_WINDOW, VIEW_ACTUAL_SIZE, VIEW_CUSTOM_ZOOM});
        viewModeComboBox.addActionListener(e -> updateViewMode());
        row2.add(viewModeComboBox);

        row2.add(new JLabel("Zoom:"));
        zoomSlider = new JSlider(25, 200, 100);
        zoomSlider.setEnabled(false);
        zoomSlider.addChangeListener(e -> {
            if (!zoomSlider.getValueIsAdjusting()) {
                zoomLevel = zoomSlider.getValue() / 100.0;
                updateCanvasSize();
            }
        });
        row2.add(zoomSlider);
        zoomLabel = new JLabel("100%");
        row2.add(zoomLabel);

        syncClipboardCheckBox = new JCheckBox("📋 Sync Clipboard", false);
        syncClipboardCheckBox.setEnabled(false);
        syncClipboardCheckBox.addActionListener(e -> toggleClipboardSync());
        row2.add(syncClipboardCheckBox);

        lockServerInputCheckBox = new JCheckBox("🔒 Lock Server Input", false);
        lockServerInputCheckBox.setEnabled(false);
        lockServerInputCheckBox.setToolTipText("Khóa chuột và phím tại máy server");
        lockServerInputCheckBox.addActionListener(e -> toggleServerInputLock());
        row2.add(lockServerInputCheckBox);

        topMainPanel.add(row1);
        topMainPanel.add(row2);
        add(topMainPanel, BorderLayout.NORTH);

        // CENTER
        JPanel centerPanel = new JPanel(new BorderLayout(5, 5));
        canvas = new ClientCanvas();
        canvas.setClient(this);
        canvas.setBackground(Color.BLACK);
        canvas.setFocusable(true);

        FileTransferHandler fileHandler = new FileTransferHandler();
        fileHandler.setClient(this);
        canvas.setTransferHandler(fileHandler);

        OptimizedMouseHandler mouseHandler = new OptimizedMouseHandler();
        mouseHandler.setClient(this);
        canvas.addMouseListener(mouseHandler);
        canvas.addMouseMotionListener(mouseHandler);
        canvas.addMouseWheelListener(mouseHandler);

        OptimizedKeyHandler keyHandler = new OptimizedKeyHandler();
        keyHandler.setClient(this);
        canvas.addKeyListener(keyHandler);

        JScrollPane scrollPane = new JScrollPane(canvas);
        scrollPane.getVerticalScrollBar().setUnitIncrement(20);
        scrollPane.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                if (currentViewMode.equals(VIEW_FIT_WINDOW)) updateFitZoom();
            }
        });
        centerPanel.add(scrollPane, BorderLayout.CENTER);

        // CHAT
        chatPanel = new JPanel(new BorderLayout(5, 5));
        chatPanel.setPreferredSize(new Dimension(300, 0));
        chatPanel.setBorder(new TitledBorder("💬 Chat"));
        chatArea = new JTextArea();
        chatArea.setEditable(false);
        chatArea.setFont(new Font("Consolas", Font.PLAIN, 12));
        chatArea.setLineWrap(true);
        chatPanel.add(new JScrollPane(chatArea), BorderLayout.CENTER);

        JPanel chatInputPanel = new JPanel(new BorderLayout());
        chatInput = new JTextField();
        chatInput.setEnabled(false);
        chatInput.addActionListener(e -> sendChatMessage());
        sendChatButton = createStyledButton("Send", new Color(33, 150, 243));
        sendChatButton.setEnabled(false);
        sendChatButton.addActionListener(e -> sendChatMessage());
        chatInputPanel.add(chatInput, BorderLayout.CENTER);
        chatInputPanel.add(sendChatButton, BorderLayout.EAST);
        chatPanel.add(chatInputPanel, BorderLayout.SOUTH);

        centerPanel.add(chatPanel, BorderLayout.EAST);
        add(centerPanel, BorderLayout.CENTER);

        setSize(Math.min(1500, screenWidth - 50), Math.min(1000, screenHeight - 100));
        setLocationRelativeTo(null);
    }

    private void toggleClipboardSync() {
        if (syncClipboardCheckBox.isSelected()) {
            startClipboardSync();
        } else {
            stopClipboardSync();
        }
    }

    private void startClipboardSync() {
        if (clipboardSyncTimer != null) {
            clipboardSyncTimer.stop();
        }

        clipboardSyncTimer = new javax.swing.Timer(500, e -> {
            String newContent = clipboardManager.getNewClipboardContent();
            if (newContent != null && connected) {
                sendClipboardToServer(newContent);
            }
        });
        clipboardSyncTimer.start();
    }

    private void stopClipboardSync() {
        if (clipboardSyncTimer != null) {
            clipboardSyncTimer.stop();
            clipboardSyncTimer = null;
        }
    }

    private void sendClipboardToServer(String content) {
        try {
            byte[] contentBytes = content.getBytes("UTF-8");
            synchronized (out) {
                out.writeByte(103); // Clipboard message type
                out.writeInt(contentBytes.length);
                out.write(contentBytes);
                out.flush();
            }
        } catch (Exception e) {
            // Ignore
        }
    }

    private void receiveClipboardFromServer(String content) {
        clipboardManager.setClipboardText(content);
    }

    private void toggleServerInputLock() {
        if (!connected) return;

        boolean lock = lockServerInputCheckBox.isSelected();
        sendInputLockCommand(lock);

        if (lock) {
            addChatMessage("System", "Server input locked", Color.RED);
        } else {
            addChatMessage("System", "Server input unlocked", new Color(76, 175, 80));
        }
    }

    private void sendInputLockCommand(boolean lock) {
        try {
            synchronized (out) {
                out.writeByte(104); // Input lock command message type
                out.writeByte(lock ? 1 : 0);
                out.flush();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private JButton createStyledButton(String text, Color color) {
        JButton btn = new JButton(text);
        btn.setBackground(color);
        btn.setForeground(Color.WHITE);
        btn.setFocusPainted(false);
        return btn;
    }

    private void sendChatMessage() {
        String msg = chatInput.getText().trim();
        if (msg.isEmpty() || !connected) return;
        try {
            byte[] bytes = msg.getBytes("UTF-8");
            synchronized (out) {
                out.writeByte(102); out.writeInt(bytes.length); out.write(bytes); out.flush();
            }
            addChatMessage("You", msg, Color.BLUE);
            chatInput.setText("");
        } catch (Exception e) {}
    }

    private void addChatMessage(String sender, String message, Color color) {
        SwingUtilities.invokeLater(() -> chatArea.append(sender + ": " + message + "\n"));
    }

    private void selectAndSendFile() {
        if (!connected) return;
        JFileChooser fc = new JFileChooser();
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            sendFile(fc.getSelectedFile());
        }
    }

    void sendFile(File file) {
        if (fileTransferInProgress.get()) return;
        new Thread(() -> {
            try {
                fileTransferInProgress.set(true);
                updateTransferStatus("Sending " + file.getName() + "...");
                byte[] name = file.getName().getBytes("UTF-8");
                synchronized (out) {
                    out.writeByte(100);
                    out.writeInt(name.length);
                    out.write(name);
                    out.writeLong(file.length());
                    try (FileInputStream fis = new FileInputStream(file)) {
                        byte[] buf = new byte[8192];
                        int r;
                        while ((r = fis.read(buf)) != -1) out.write(buf, 0, r);
                    }
                    out.flush();
                }
                updateTransferStatus("Sent successfully!");
            } catch (Exception e) {
                updateTransferStatus("Send Failed!");
            } finally {
                fileTransferInProgress.set(false);
            }
        }).start();
    }

    private void updateTransferStatus(String s) {
        SwingUtilities.invokeLater(() -> transferLabel.setText(s));
    }

    private void updateViewMode() {
        currentViewMode = (String) viewModeComboBox.getSelectedItem();
        if (VIEW_FIT_WINDOW.equals(currentViewMode)) updateFitZoom();
        else if (VIEW_ACTUAL_SIZE.equals(currentViewMode)) { zoomLevel = 1.0; updateCanvasSize(); }
        zoomSlider.setEnabled(VIEW_CUSTOM_ZOOM.equals(currentViewMode));
    }

    private void updateFitZoom() {
        if (screenImage == null) return;
        JViewport vp = ((JScrollPane) canvas.getParent().getParent()).getViewport();
        double sx = (double) vp.getWidth() / serverWidth;
        double sy = (double) vp.getHeight() / serverHeight;
        zoomLevel = Math.min(sx, sy);
        updateCanvasSize();
    }

    void updateCanvasSize() {
        if (screenImage == null) return;
        canvas.setPreferredSize(new Dimension((int) (serverWidth * zoomLevel), (int) (serverHeight * zoomLevel)));
        canvas.revalidate();
        recreateVolatileImage();
        zoomLabel.setText((int) (zoomLevel * 100) + "%");
    }

    void recreateVolatileImage() {
        try {
            if (canvas.getGraphicsConfiguration() != null)
                volatileImage = canvas.getGraphicsConfiguration().createCompatibleVolatileImage(
                        (int) (serverWidth * zoomLevel), (int) (serverHeight * zoomLevel));
        } catch (Exception e) {}
    }

    private void connectToServer() {
        new Thread(() -> {
            try {
                String host = serverField.getText();
                int port = Integer.parseInt(portField.getText());

                socket = new Socket(host, port);
                in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

                performHandshake();
                readServerInit();

                connected = true;
                SwingUtilities.invokeLater(() -> {
                    connectButton.setEnabled(false); disconnectButton.setEnabled(true);
                    sendFileButton.setEnabled(true); chatInput.setEnabled(true); sendChatButton.setEnabled(true);
                    syncClipboardCheckBox.setEnabled(true);
                    lockServerInputCheckBox.setEnabled(true);
                    statusLabel.setText("🟢 CONNECTED"); statusLabel.setForeground(new Color(76, 175, 80));
                });

                startInputThread();
                new Thread(this::continuousFrameRequest).start();
                readServerMessages();

            } catch (Exception e) {
                SwingUtilities.invokeLater(() ->
                        JOptionPane.showMessageDialog(this, "Connection failed: " + e.getMessage())
                );
                disconnect();
            }
        }).start();
    }

    private void performHandshake() throws IOException {
        byte[] ver = new byte[12]; in.readFully(ver);
        out.writeBytes("RFB 003.008\n"); out.flush();
        int numSec = in.readByte();
        byte[] types = new byte[numSec]; in.readFully(types);

        int type = 1;
        for (byte t : types) if (t == 2) type = 2;
        out.writeByte(type); out.flush();

        if (type == 2) {
            byte[] challenge = new byte[16]; in.readFully(challenge);
            String pwd = JOptionPane.showInputDialog("Enter Server Password:");
            if (pwd == null) throw new IOException("No password");
            out.write(encryptChallenge(challenge, pwd)); out.flush();
            int res = in.readInt();
            if (res != 0) throw new IOException("Auth Failed");
        } else {
            in.readInt();
        }
        out.writeByte(1); out.flush();
    }

    private byte[] encryptChallenge(byte[] challenge, String password) {
        try {
            byte[] key = new byte[8];
            byte[] p = password.getBytes("UTF-8");
            System.arraycopy(p, 0, key, 0, Math.min(p.length, 8));
            for (int i = 0; i < 8; i++) key[i] = reverseBits(key[i]);
            SecretKeySpec k = new SecretKeySpec(key, "DES");
            Cipher c = Cipher.getInstance("DES/ECB/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, k);
            return c.doFinal(challenge);
        } catch (Exception e) { return new byte[16]; }
    }

    private byte reverseBits(byte b) {
        int r = 0;
        for (int i = 0; i < 8; i++) { r <<= 1; r |= (b & 1); b >>= 1; }
        return (byte) r;
    }

    private void readServerInit() throws IOException {
        serverWidth = in.readShort() & 0xFFFF;
        serverHeight = in.readShort() & 0xFFFF;
        in.skipBytes(16);
        int nameLen = in.readInt();
        byte[] name = new byte[nameLen]; in.readFully(name);

        SwingUtilities.invokeLater(() -> {
            screenImage = new BufferedImage(serverWidth, serverHeight, BufferedImage.TYPE_INT_RGB);
            updateViewMode();
        });
    }

    private void continuousFrameRequest() {
        while (connected) {
            try {
                Thread.sleep(50);
                synchronized (out) {
                    out.writeByte(3); out.writeByte(1); out.writeShort(0); out.writeShort(0);
                    out.writeShort(serverWidth); out.writeShort(serverHeight); out.flush();
                }
            } catch (Exception e) {}
        }
    }

    private void startInputThread() {
        inputThreadRunning.set(true);
        new Thread(() -> {
            while (connected && inputThreadRunning.get()) {
                InputCommand cmd = inputQueue.poll();
                if (cmd != null) try { cmd.execute(); } catch (Exception e) {}
                else try { Thread.sleep(1); } catch (Exception e) {}
            }
        }).start();
    }

    public interface InputCommand { void execute() throws IOException; }

    private void readServerMessages() {
        while (connected) {
            try {
                int msgType = in.readByte() & 0xFF;
                switch (msgType) {
                    case 0: handleFramebufferUpdate(); break;
                    case 2: Toolkit.getDefaultToolkit().beep(); break;
                    case 101: updateTransferStatus("File Sent OK!"); break;
                    case 102:
                        int len = in.readInt();
                        byte[] b = new byte[len]; in.readFully(b);
                        addChatMessage("Server", new String(b, "UTF-8"), Color.RED);
                        break;
                    case 103:
                        int clipLen = in.readInt();
                        byte[] clipBytes = new byte[clipLen]; in.readFully(clipBytes);
                        receiveClipboardFromServer(new String(clipBytes, "UTF-8"));
                        break;
                }
            } catch (IOException e) {
                disconnect();
            }
        }
    }

    private void handleFramebufferUpdate() throws IOException {
        in.readByte();
        int numRects = in.readShort() & 0xFFFF;

        for (int i = 0; i < numRects; i++) {
            int x = in.readShort() & 0xFFFF;
            int y = in.readShort() & 0xFFFF;
            int w = in.readShort() & 0xFFFF;
            int h = in.readShort() & 0xFFFF;
            int encoding = in.readInt();

            if (encoding == 1) {
                int length = in.readInt();
                byte[] jpegData = new byte[length];
                in.readFully(jpegData);

                ByteArrayInputStream bais = new ByteArrayInputStream(jpegData);
                BufferedImage chunk = ImageIO.read(bais);

                if (chunk != null) {
                    Graphics2D g = screenImage.createGraphics();
                    g.drawImage(chunk, x, y, null);
                    g.dispose();
                }
            }
        }
        frameReady = true;

        int count = frameCount.incrementAndGet();
        if (System.nanoTime() - lastFpsTime >= 1_000_000_000L) {
            SwingUtilities.invokeLater(() -> fpsLabel.setText("FPS: " + count));
            frameCount.set(0);
            lastFpsTime = System.nanoTime();
        }
    }

    public void disconnect() {
        connected = false;
        stopClipboardSync();

        // Unlock server input before disconnect
        if (lockServerInputCheckBox.isSelected()) {
            sendInputLockCommand(false);
        }

        try { if (socket != null) socket.close(); } catch (Exception e) {}
        SwingUtilities.invokeLater(() -> {
            connectButton.setEnabled(true); disconnectButton.setEnabled(false);
            sendFileButton.setEnabled(false); chatInput.setEnabled(false); sendChatButton.setEnabled(false);
            syncClipboardCheckBox.setEnabled(false); syncClipboardCheckBox.setSelected(false);
            lockServerInputCheckBox.setEnabled(false); lockServerInputCheckBox.setSelected(false);
            statusLabel.setText("⚫ OFFLINE"); statusLabel.setForeground(Color.RED);
        });
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new RFBClient().setVisible(true));
    }
}