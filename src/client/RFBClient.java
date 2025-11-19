package client;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.VolatileImage;
import java.io.*;
import java.net.Socket;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class RFBClient extends JFrame {
    private Socket socket;
    private DataInputStream in;
    DataOutputStream out;
    BufferedImage screenImage;
    VolatileImage volatileImage;
    ClientCanvas canvas;

    private JTextField serverField, portField;
    private JButton connectButton, disconnectButton, sendFileButton;
    private JLabel statusLabel, fpsLabel, latencyLabel, zoomLabel, transferLabel;
    JComboBox<String> viewModeComboBox;
    JSlider zoomSlider;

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

    private int[] pixels;

    private BufferedImage[] buffers = new BufferedImage[3];
    private int[][] bufferPixels = new int[3][];
    private final AtomicInteger writeBuffer = new AtomicInteger(0);
    private final AtomicInteger readBuffer = new AtomicInteger(0);
    volatile boolean frameReady = false;

    private static final String VIEW_FIT_WINDOW = "Fit Window";
    private static final String VIEW_ACTUAL_SIZE = "Actual Size";
    static final String VIEW_CUSTOM_ZOOM = "Custom Zoom";
    String currentViewMode = VIEW_FIT_WINDOW;

    double zoomLevel = 1.0;
    private double fitZoomLevel = 1.0;

    private Timer renderTimer;
    private final AtomicBoolean rendering = new AtomicBoolean(false);
    final AtomicBoolean fileTransferInProgress = new AtomicBoolean(false);

    private String savedPassword = null;

    public RFBClient() {
        initializeUI();
        startContinuousRendering();
    }

    private void startContinuousRendering() {
        renderTimer = new Timer(8, e -> {
            if (frameReady && !rendering.getAndSet(true)) {
                canvas.paintImmediately(0, 0, canvas.getWidth(), canvas.getHeight());
                rendering.set(false);
            }
        });
        renderTimer.start();
    }

    private void initializeUI() {
        setTitle("RFB Client - Ultra Smooth + File Transfer + Chat + Auth");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLayout(new BorderLayout(5, 5));

        GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsDevice gd = ge.getDefaultScreenDevice();
        DisplayMode dm = gd.getDisplayMode();
        int screenWidth = dm.getWidth();
        int screenHeight = dm.getHeight();

        JPanel topMainPanel = new JPanel();
        topMainPanel.setLayout(new BoxLayout(topMainPanel, BoxLayout.Y_AXIS));
        topMainPanel.setBackground(new Color(245, 245, 245));
        topMainPanel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        // HÀNG 1: Connection + File Transfer
        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        row1.setBackground(new Color(245, 245, 245));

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

        JSeparator sep1 = new JSeparator(SwingConstants.VERTICAL);
        sep1.setPreferredSize(new Dimension(2, 28));
        row1.add(sep1);

        sendFileButton = createStyledButton("📤 SEND FILE", new Color(33, 150, 243));
        sendFileButton.setPreferredSize(new Dimension(130, 30));
        sendFileButton.setEnabled(false);
        sendFileButton.addActionListener(e -> selectAndSendFile());
        row1.add(sendFileButton);

        JSeparator sep2 = new JSeparator(SwingConstants.VERTICAL);
        sep2.setPreferredSize(new Dimension(2, 28));
        row1.add(sep2);

        statusLabel = new JLabel("⚫ OFFLINE");
        statusLabel.setForeground(Color.RED);
        statusLabel.setFont(new Font("Arial", Font.BOLD, 11));
        row1.add(statusLabel);

        fpsLabel = new JLabel("FPS: 0");
        fpsLabel.setFont(new Font("Monospaced", Font.PLAIN, 11));
        row1.add(fpsLabel);

        latencyLabel = new JLabel("Latency: 0ms");
        latencyLabel.setFont(new Font("Monospaced", Font.PLAIN, 11));
        row1.add(latencyLabel);

        transferLabel = new JLabel("");
        transferLabel.setFont(new Font("Arial", Font.BOLD, 11));
        transferLabel.setForeground(new Color(255, 87, 34));
        row1.add(transferLabel);

        // HÀNG 2: View Controls
        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        row2.setBackground(new Color(245, 245, 245));

        row2.add(new JLabel("View:"));
        viewModeComboBox = new JComboBox<>(new String[]{
                VIEW_FIT_WINDOW, VIEW_ACTUAL_SIZE, VIEW_CUSTOM_ZOOM
        });
        viewModeComboBox.addActionListener(e -> updateViewMode());
        row2.add(viewModeComboBox);

        row2.add(new JLabel("Zoom:"));
        zoomSlider = new JSlider(25, 200, 100);
        zoomSlider.setPreferredSize(new Dimension(180, 30));
        zoomSlider.setMajorTickSpacing(25);
        zoomSlider.setPaintTicks(true);
        zoomSlider.setEnabled(false);
        zoomSlider.addChangeListener(e -> {
            if (!zoomSlider.getValueIsAdjusting()) {
                zoomLevel = zoomSlider.getValue() / 100.0;
                updateCanvasSize();
            }
        });
        row2.add(zoomSlider);

        zoomLabel = new JLabel("100%");
        zoomLabel.setFont(new Font("Arial", Font.BOLD, 12));
        row2.add(zoomLabel);

        topMainPanel.add(row1);
        topMainPanel.add(row2);
        add(topMainPanel, BorderLayout.NORTH);

        // CENTER: Canvas + Chat panel
        JPanel centerPanel = new JPanel(new BorderLayout(5, 5));

        canvas = new ClientCanvas();
        canvas.setClient(this);
        canvas.setPreferredSize(new Dimension(1280, 720));
        canvas.setBackground(Color.BLACK);
        canvas.setFocusable(true);
        canvas.setIgnoreRepaint(true);
        canvas.setTransferHandler(new FileTransferHandler());

        OptimizedMouseHandler mouseHandler = new OptimizedMouseHandler();
        mouseHandler.setClient(this);
        canvas.addMouseListener(mouseHandler);
        canvas.addMouseMotionListener(mouseHandler);
        canvas.addMouseWheelListener(mouseHandler);
        canvas.addKeyListener(new OptimizedKeyHandler());

        JScrollPane scrollPane = new JScrollPane(canvas);
        scrollPane.setPreferredSize(new Dimension(
                Math.min(1400, screenWidth - 50),
                Math.min(900, screenHeight - 150)
        ));
        scrollPane.getVerticalScrollBar().setUnitIncrement(20);
        scrollPane.getHorizontalScrollBar().setUnitIncrement(20);
        scrollPane.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                if (currentViewMode.equals(VIEW_FIT_WINDOW)) {
                    updateFitZoom();
                }
            }
        });

        centerPanel.add(scrollPane, BorderLayout.CENTER);

        // CHAT PANEL - Right side
        chatPanel = new JPanel(new BorderLayout(5, 5));
        chatPanel.setPreferredSize(new Dimension(300, 0));
        chatPanel.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(new Color(33, 150, 243), 2),
                "💬 Chat with Server",
                TitledBorder.LEFT,
                TitledBorder.TOP,
                new Font("Arial", Font.BOLD, 12),
                new Color(33, 150, 243)
        ));

        chatArea = new JTextArea();
        chatArea.setEditable(false);
        chatArea.setFont(new Font("Consolas", Font.PLAIN, 11));
        chatArea.setLineWrap(true);
        chatArea.setWrapStyleWord(true);
        chatArea.setBackground(new Color(250, 250, 250));
        JScrollPane chatScroll = new JScrollPane(chatArea);
        chatScroll.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_ALWAYS);

        JPanel chatInputPanel = new JPanel(new BorderLayout(5, 5));
        chatInputPanel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));

        chatInput = new JTextField();
        chatInput.setFont(new Font("Arial", Font.PLAIN, 12));
        chatInput.setEnabled(false);
        chatInput.addActionListener(e -> sendChatMessage());

        sendChatButton = createStyledButton("Send", new Color(33, 150, 243));
        sendChatButton.setPreferredSize(new Dimension(70, 28));
        sendChatButton.setEnabled(false);
        sendChatButton.addActionListener(e -> sendChatMessage());

        chatInputPanel.add(chatInput, BorderLayout.CENTER);
        chatInputPanel.add(sendChatButton, BorderLayout.EAST);

        chatPanel.add(chatScroll, BorderLayout.CENTER);
        chatPanel.add(chatInputPanel, BorderLayout.SOUTH);

        centerPanel.add(chatPanel, BorderLayout.EAST);
        add(centerPanel, BorderLayout.CENTER);

        JPanel statusBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 3));
        statusBar.setBackground(new Color(240, 240, 240));
        statusBar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Color.LIGHT_GRAY));
        JLabel tipLabel = new JLabel("💡 Drag & Drop files • Ctrl+Wheel to zoom • Chat with server • 🔐 Secure connection");
        tipLabel.setFont(new Font("Arial", Font.PLAIN, 10));
        tipLabel.setForeground(Color.GRAY);
        statusBar.add(tipLabel);
        add(statusBar, BorderLayout.SOUTH);

        setSize(Math.min(1750, screenWidth - 20), Math.min(1000, screenHeight - 50));
        setLocationRelativeTo(null);

        addChatMessage("System", "Chat ready. Connect to start chatting.", new Color(100, 100, 100));
    }

    private void sendChatMessage() {
        String message = chatInput.getText().trim();
        if (message.isEmpty() || !connected) return;

        try {
            byte[] msgBytes = message.getBytes("UTF-8");
            synchronized (out) {
                out.writeByte(102);
                out.writeInt(msgBytes.length);
                out.write(msgBytes);
                out.flush();
            }

            addChatMessage("You", message, new Color(33, 150, 243));
            chatInput.setText("");
        } catch (IOException e) {
            addChatMessage("System", "Failed to send message", Color.RED);
        }
    }

    private void addChatMessage(String sender, String message, Color color) {
        SwingUtilities.invokeLater(() -> {
            String time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
            chatArea.append("[" + time + "] " + sender + ": " + message + "\n");
            chatArea.setCaretPosition(chatArea.getDocument().getLength());
        });
    }

    private JButton createStyledButton(String text, Color color) {
        JButton btn = new JButton(text);
        btn.setBackground(color);
        btn.setForeground(Color.WHITE);
        btn.setFocusPainted(false);
        btn.setBorderPainted(false);
        btn.setFont(new Font("Arial", Font.BOLD, 11));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setPreferredSize(new Dimension(100, 30));
        return btn;
    }

    private void selectAndSendFile() {
        if (!connected || fileTransferInProgress.get()) return;

        JFileChooser fileChooser = new JFileChooser();
        fileChooser.setDialogTitle("Select File to Send");

        if (fileChooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            sendFile(fileChooser.getSelectedFile());
        }
    }

    void sendFile(File file) {
        if (!file.exists() || !file.isFile()) {
            JOptionPane.showMessageDialog(this, "Invalid file!", "Error", JOptionPane.ERROR_MESSAGE);
            return;
        }

        if (file.length() > 100 * 1024 * 1024) {
            JOptionPane.showMessageDialog(this, "File too large! Max: 100MB", "Error", JOptionPane.ERROR_MESSAGE);
            return;
        }

        if (!fileTransferInProgress.compareAndSet(false, true)) {
            JOptionPane.showMessageDialog(this, "Transfer in progress!", "Info", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        new Thread(() -> {
            try {
                updateTransferStatus("Sending: " + file.getName());
                addChatMessage("System", "Sending file: " + file.getName(), new Color(255, 152, 0));

                byte[] fileNameBytes = file.getName().getBytes("UTF-8");
                long fileSize = file.length();

                synchronized (out) {
                    out.writeByte(100);
                    out.writeInt(fileNameBytes.length);
                    out.write(fileNameBytes);
                    out.writeLong(fileSize);

                    try (FileInputStream fis = new FileInputStream(file)) {
                        byte[] buffer = new byte[8192];
                        long sent = 0;
                        int read;

                        while ((read = fis.read(buffer)) != -1) {
                            out.write(buffer, 0, read);
                            sent += read;
                            int progress = (int) ((sent * 100) / fileSize);
                            updateTransferStatus("Sending: " + progress + "%");
                        }
                    }
                    out.flush();
                }

                waitForFileConfirmation();

                SwingUtilities.invokeLater(() -> {
                    addChatMessage("System", "File sent successfully!", new Color(76, 175, 80));
                    updateTransferStatus("");
                });

            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> {
                    addChatMessage("System", "Failed to send file: " + e.getMessage(), Color.RED);
                    updateTransferStatus("");
                });
            } finally {
                fileTransferInProgress.set(false);
            }
        }, "FileSender").start();
    }

    private void waitForFileConfirmation() throws IOException {
        long startTime = System.currentTimeMillis();
        while (System.currentTimeMillis() - startTime < 5000) {
            if (in.available() > 0) {
                int msgType = in.readByte() & 0xFF;
                if (msgType == 101) return;
            }
            try { Thread.sleep(50); } catch (InterruptedException e) { break; }
        }
    }

    private void updateTransferStatus(String text) {
        SwingUtilities.invokeLater(() -> transferLabel.setText(text));
    }

    private void updateViewMode() {
        currentViewMode = (String) viewModeComboBox.getSelectedItem();
        switch (currentViewMode) {
            case VIEW_FIT_WINDOW:
                zoomSlider.setEnabled(false);
                updateFitZoom();
                break;
            case VIEW_ACTUAL_SIZE:
                zoomSlider.setEnabled(false);
                zoomLevel = 1.0;
                updateCanvasSize();
                break;
            case VIEW_CUSTOM_ZOOM:
                zoomSlider.setEnabled(true);
                zoomLevel = zoomSlider.getValue() / 100.0;
                updateCanvasSize();
                break;
        }
    }

    private void updateFitZoom() {
        if (screenImage == null) return;
        JScrollPane scrollPane = (JScrollPane) canvas.getParent().getParent();
        JViewport viewport = scrollPane.getViewport();
        Dimension viewportSize = viewport.getSize();
        double scaleX = (double) viewportSize.width / serverWidth;
        double scaleY = (double) viewportSize.height / serverHeight;
        fitZoomLevel = Math.min(scaleX, scaleY);
        fitZoomLevel = Math.max(0.25, Math.min(2.0, fitZoomLevel));
        zoomLevel = fitZoomLevel;
        updateCanvasSize();
    }

    void updateCanvasSize() {
        if (screenImage == null) return;
        int displayWidth = (int) (serverWidth * zoomLevel);
        int displayHeight = (int) (serverHeight * zoomLevel);
        canvas.setPreferredSize(new Dimension(displayWidth, displayHeight));
        canvas.revalidate();
        int zoomPercent = (int) (zoomLevel * 100);
        zoomLabel.setText(zoomPercent + "%");
        if (!currentViewMode.equals(VIEW_CUSTOM_ZOOM)) {
            zoomSlider.setValue(zoomPercent);
        }
        recreateVolatileImage();
    }

    void recreateVolatileImage() {
        if (canvas == null || screenImage == null) return;
        GraphicsConfiguration gc = canvas.getGraphicsConfiguration();
        if (gc != null) {
            int displayWidth = (int) (serverWidth * zoomLevel);
            int displayHeight = (int) (serverHeight * zoomLevel);
            if (displayWidth > 0 && displayHeight > 0) {
                try {
                    volatileImage = gc.createCompatibleVolatileImage(displayWidth, displayHeight);
                } catch (Exception e) {
                    volatileImage = null;
                }
            }
        }
    }

    private void connectToServer() {
        String server = serverField.getText().trim();
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "Invalid port!");
            return;
        }

        new Thread(() -> {
            try {
                updateStatus("⚫ CONNECTING...", Color.ORANGE);

                socket = new Socket(server, port);
                socket.setTcpNoDelay(true);
                socket.setKeepAlive(true);
                socket.setSendBufferSize(64 * 1024);
                socket.setReceiveBufferSize(2 * 1024 * 1024);
                socket.setPerformancePreferences(0, 1, 0);
                socket.setTrafficClass(0x10);

                in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 524288));
                out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 16384));

                performHandshake();
                readServerInit();

                connected = true;

                SwingUtilities.invokeLater(() -> {
                    connectButton.setEnabled(false);
                    disconnectButton.setEnabled(true);
                    sendFileButton.setEnabled(true);
                    chatInput.setEnabled(true);
                    sendChatButton.setEnabled(true);
                    serverField.setEnabled(false);
                    portField.setEnabled(false);
                    updateStatus("⚫ CONNECTED", new Color(76, 175, 80));
                    canvas.requestFocus();
                    updateViewMode();
                    addChatMessage("System", "Connected to server!", new Color(76, 175, 80));
                });

                startInputThread();

                Thread frameRequester = new Thread(this::continuousFrameRequest, "FrameRequester");
                frameRequester.setPriority(Thread.MAX_PRIORITY);
                frameRequester.start();

                Thread.currentThread().setPriority(Thread.MAX_PRIORITY);
                readServerMessages();

            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> {
                    JOptionPane.showMessageDialog(this, "Failed: " + e.getMessage());
                    updateStatus("⚫ FAILED", Color.RED);
                    addChatMessage("System", "Connection failed", Color.RED);
                });
            }
        }, "VNC-Connect").start();
    }

    private void performHandshake() throws IOException {
        // 1. Receive server version
        byte[] serverVersion = new byte[12];
        in.readFully(serverVersion);
        String serverVer = new String(serverVersion).trim();
        addChatMessage("System", "Server: " + serverVer, Color.GRAY);

        // 2. Send client version
        out.writeBytes("RFB 003.008\n");
        out.flush();

        // 3. Receive security types
        int numSecTypes = in.readByte() & 0xFF;

        if (numSecTypes == 0) {
            // Connection failed
            int reasonLen = in.readInt();
            byte[] reason = new byte[reasonLen];
            in.readFully(reason);
            throw new IOException("Server refused: " + new String(reason));
        }

        byte[] secTypes = new byte[numSecTypes];
        in.readFully(secTypes);

        // 4. Choose security type (prefer VNC Auth over None)
        int chosenType = 1; // Default to None
        for (byte type : secTypes) {
            if (type == 2) {
                chosenType = 2;
                break;
            }
        }

        out.writeByte(chosenType);
        out.flush();

        // 5. Perform authentication based on type
        if (chosenType == 1) {
            // No authentication
            int secResult = in.readInt();
            if (secResult != 0) {
                throw new IOException("Security handshake failed");
            }
            addChatMessage("System", "✅ Connected (No Auth)", new Color(76, 175, 80));

        } else if (chosenType == 2) {
            // VNC Authentication
            if (!performVNCAuthentication()) {
                throw new IOException("Authentication failed - Wrong password");
            }
            addChatMessage("System", "✅ Authenticated successfully", new Color(76, 175, 80));
        }

        // 6. ClientInit - shared flag
        out.writeByte(1); // Shared desktop
        out.flush();
    }

    private boolean performVNCAuthentication() throws IOException {
        // 1. Receive 16-byte challenge from server
        byte[] challenge = new byte[16];
        in.readFully(challenge);

        addChatMessage("System", "🔑 Authentication required", Color.ORANGE);

        // 2. Ask user for password
        String password = promptForPassword();

        if (password == null || password.isEmpty()) {
            return false;
        }

        // Save password for this session
        savedPassword = password;

        // 3. Encrypt challenge with password
        byte[] response = encryptChallenge(challenge, password);

        // 4. Send encrypted response
        out.write(response);
        out.flush();

        addChatMessage("System", "🔐 Sent encrypted response", Color.ORANGE);

        // 5. Receive security result
        int result = in.readInt();

        if (result != 0) {
            // Authentication failed - read reason if available
            try {
                int reasonLen = in.readInt();
                if (reasonLen > 0 && reasonLen < 10000) {
                    byte[] reasonBytes = new byte[reasonLen];
                    in.readFully(reasonBytes);
                    String reason = new String(reasonBytes, "UTF-8");
                    addChatMessage("System", "❌ Auth failed: " + reason, Color.RED);
                }
            } catch (Exception e) {
                addChatMessage("System", "❌ Wrong password!", Color.RED);
            }
            return false;
        }

        return true;
    }

    private String promptForPassword() {
        // Use saved password if available
        if (savedPassword != null) {
            int choice = JOptionPane.showConfirmDialog(
                    this,
                    "Use saved password?",
                    "VNC Authentication",
                    JOptionPane.YES_NO_OPTION
            );
            if (choice == JOptionPane.YES_OPTION) {
                return savedPassword;
            }
        }

        JPasswordField passwordField = new JPasswordField(20);
        JCheckBox rememberBox = new JCheckBox("Remember for this session");

        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));

        JLabel label = new JLabel("🔐 Enter VNC Password:");
        label.setFont(new Font("Arial", Font.BOLD, 12));
        panel.add(label);
        panel.add(Box.createVerticalStrut(10));
        panel.add(passwordField);
        panel.add(Box.createVerticalStrut(5));
        panel.add(rememberBox);

        int result = JOptionPane.showConfirmDialog(
                this,
                panel,
                "VNC Authentication Required",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE
        );

        if (result == JOptionPane.OK_OPTION) {
            String pass = new String(passwordField.getPassword());
            if (rememberBox.isSelected()) {
                savedPassword = pass;
            }
            return pass;
        }

        return null;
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
            addChatMessage("System", "❌ Encryption error: " + e.getMessage(), Color.RED);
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

    private void continuousFrameRequest() {
        try {
            Thread.sleep(100);
            sendFramebufferUpdateRequest(false);
            while (connected) {
                Thread.sleep(1);
                if (connected) sendFramebufferUpdateRequest(true);
            }
        } catch (InterruptedException e) {}
    }

    private void readServerInit() throws IOException {
        serverWidth = in.readShort() & 0xFFFF;
        serverHeight = in.readShort() & 0xFFFF;
        in.skipBytes(16);

        int nameLen = in.readInt();
        byte[] nameBytes = new byte[nameLen];
        in.readFully(nameBytes);
        String desktopName = new String(nameBytes);

        SwingUtilities.invokeLater(() -> {
            setTitle("VNC - " + desktopName + " (" + serverWidth + "x" + serverHeight + ")");

            for (int i = 0; i < 3; i++) {
                buffers[i] = new BufferedImage(serverWidth, serverHeight, BufferedImage.TYPE_INT_RGB);
                bufferPixels[i] = ((DataBufferInt) buffers[i].getRaster().getDataBuffer()).getData();
            }

            screenImage = buffers[0];
            pixels = bufferPixels[0];
            canvas.setPreferredSize(new Dimension(serverWidth, serverHeight));
            canvas.revalidate();
            recreateVolatileImage();
        });
    }

    private void readServerMessages() {
        lastFpsTime = System.nanoTime();
        while (connected) {
            try {
                long frameStart = System.nanoTime();
                int msgType = in.readByte() & 0xFF;

                switch (msgType) {
                    case 0:
                        handleFramebufferUpdate();
                        long latency = (System.nanoTime() - frameStart) / 1_000_000;
                        updateLatency(latency);
                        break;
                    case 1:
                        handleSetColorMap();
                        break;
                    case 2:
                        Toolkit.getDefaultToolkit().beep();
                        break;
                    case 3:
                        handleServerCutText();
                        break;
                    case 101:
                        break;
                    case 102:
                        handleChatMessage();
                        break;
                }
            } catch (IOException e) {
                if (connected) disconnect();
                break;
            }
        }
    }

    private void handleChatMessage() throws IOException {
        int msgLen = in.readInt();
        byte[] msgBytes = new byte[msgLen];
        in.readFully(msgBytes);
        String message = new String(msgBytes, "UTF-8");
        addChatMessage("Server", message, new Color(255, 87, 34));
    }

    private void handleFramebufferUpdate() throws IOException {
        in.readByte();
        int numRects = in.readShort() & 0xFFFF;
        int writeIdx = writeBuffer.get();
        int[] currentPixels = bufferPixels[writeIdx];

        for (int i = 0; i < numRects; i++) {
            int x = in.readShort() & 0xFFFF;
            int y = in.readShort() & 0xFFFF;
            int w = in.readShort() & 0xFFFF;
            int h = in.readShort() & 0xFFFF;
            int encoding = in.readInt();

            if (encoding == 0 && currentPixels != null) {
                for (int row = 0; row < h; row++) {
                    int offset = (y + row) * serverWidth + x;
                    for (int col = 0; col < w; col++) {
                        int pixel = in.readInt();
                        int idx = offset + col;
                        if (idx >= 0 && idx < currentPixels.length) {
                            currentPixels[idx] = pixel;
                        }
                    }
                }
            }
        }

        int oldReadBuffer = readBuffer.getAndSet(writeIdx);
        writeBuffer.set(oldReadBuffer);
        screenImage = buffers[readBuffer.get()];
        pixels = bufferPixels[readBuffer.get()];
        frameReady = true;

        int count = frameCount.incrementAndGet();
        long now = System.nanoTime();
        long elapsed = now - lastFpsTime;

        if (elapsed >= 1_000_000_000L) {
            double fps = count / (elapsed / 1_000_000_000.0);
            SwingUtilities.invokeLater(() -> fpsLabel.setText(String.format("FPS: %.0f", fps)));
            frameCount.set(0);
            lastFpsTime = now;
        }
    }

    private void handleSetColorMap() throws IOException {
        in.skipBytes(1);
        int firstColor = in.readShort() & 0xFFFF;
        int numColors = in.readShort() & 0xFFFF;
        in.skipBytes(numColors * 6);
    }

    private void handleServerCutText() throws IOException {
        in.skipBytes(3);
        int length = in.readInt();
        if (length > 0 && length < 1000000) in.skipBytes(length);
    }

    private void sendFramebufferUpdateRequest(boolean incremental) {
        if (!connected) return;
        try {
            synchronized (out) {
                out.writeByte(3);
                out.writeByte(incremental ? 1 : 0);
                out.writeShort(0);
                out.writeShort(0);
                out.writeShort(serverWidth);
                out.writeShort(serverHeight);
                out.flush();
            }
        } catch (IOException e) {
            disconnect();
        }
    }

    private void startInputThread() {
        if (inputThreadRunning.compareAndSet(false, true)) {
            Thread inputThread = new Thread(() -> {
                while (connected && inputThreadRunning.get()) {
                    try {
                        InputCommand cmd = inputQueue.poll();
                        if (cmd != null) cmd.execute();
                        else Thread.yield();
                    } catch (Exception e) {}
                }
                inputThreadRunning.set(false);
            }, "InputSender");
            inputThread.setPriority(Thread.MAX_PRIORITY);
            inputThread.start();
        }
    }

    public  interface InputCommand {
        void execute() throws IOException;
    }

    public void disconnect() {
        connected = false;
        inputThreadRunning.set(false);
        frameReady = false;

        try {
            if (socket != null && !socket.isClosed()) socket.close();
        } catch (IOException e) {}

        SwingUtilities.invokeLater(() -> {
            connectButton.setEnabled(true);
            disconnectButton.setEnabled(false);
            sendFileButton.setEnabled(false);
            chatInput.setEnabled(false);
            sendChatButton.setEnabled(false);
            serverField.setEnabled(true);
            portField.setEnabled(true);
            updateStatus("⚫ OFFLINE", Color.RED);
            fpsLabel.setText("FPS: 0");
            latencyLabel.setText("Latency: 0ms");
            transferLabel.setText("");
            addChatMessage("System", "Disconnected from server", Color.RED);
            setTitle("RFB Client - Ultra Smooth + File Transfer + Chat + Auth");
        });
    }

    private void updateStatus(String text, Color color) {
        SwingUtilities.invokeLater(() -> {
            statusLabel.setText(text);
            statusLabel.setForeground(color);
        });
    }

    private void updateLatency(long ms) {
        SwingUtilities.invokeLater(() -> latencyLabel.setText("Latency: " + ms + "ms"));
    }

    public static void main(String[] args) {
        System.setProperty("sun.java2d.opengl", "true");
        System.setProperty("sun.java2d.d3d", "true");
        System.setProperty("sun.java2d.accthreshold", "0");
        System.setProperty("sun.java2d.translaccel", "true");
        System.setProperty("sun.java2d.ddforcevram", "true");
        System.setProperty("sun.java2d.ddoffscreen", "true");
        System.setProperty("sun.java2d.noddraw", "false");

        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception e) {
                e.printStackTrace();
            }
            new RFBClient().setVisible(true);
        });
    }
}