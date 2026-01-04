package server;

import utils.NgrokManager;
import utils.ClipboardManager;
import utils.InputLocker;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import javax.swing.*;
import javax.swing.Timer;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.datatransfer.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class RFBServer extends JFrame {
    private ServerSocket serverSocket;
    Robot robot;
    private volatile boolean serverRunning = false;

    // Ngrok
    private NgrokManager ngrokManager;
    private boolean useNgrok = false;

    // Clipboard & Input Lock
    private ClipboardManager clipboardManager;
    private InputLocker inputLocker;
    private javax.swing.Timer clipboardSyncTimer;

    private JButton startButton, stopButton, openFolderButton;
    private JTextField portField, qualityField;
    private JTextArea logArea;
    private JLabel statusLabel;
    JLabel fpsLabel;
    JLabel clientsLabel;
    private JLabel latencyLabel;
    JLabel filesLabel;
    private JComboBox<String> resolutionComboBox;
    private JTextField savePathField;
    private JButton browseFolderButton;

    // Ngrok UI
    private JCheckBox useNgrokCheckBox;
    private JLabel ngrokUrlLabel;
    private JButton copyUrlButton;

    // Clipboard & Input Lock UI
    private JCheckBox syncClipboardCheckBox;
    private JLabel inputLockStatusLabel;

    // Authentication UI
    private JPasswordField passwordField;
    private JCheckBox enableAuthCheckBox;
    boolean authEnabled = true;
    String serverPassword = "123456";

    private JTextArea chatArea;
    private JTextField chatInput;
    private JButton sendChatButton;
    private JPanel chatPanel;

    private Map<String, String> resolutions = new LinkedHashMap<>();
    private String currentResolution = "auto";
    int virtualWidth = 1920;
    int virtualHeight = 1080;
    AtomicInteger activeClients = new AtomicInteger(0);
    AtomicInteger filesReceived = new AtomicInteger(0);
    private int quality = 10;
    String savePath = System.getProperty("user.home") + File.separator + "VNC_Received";

    BufferedImage sharedScreen;
    int[] sharedPixels;
    final AtomicLong frameVersion = new AtomicLong(0);

    private Thread captureThread;
    Set<ClientHandler> clients = ConcurrentHashMap.newKeySet();

    final ExecutorService inputExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "InputProcessor");
        t.setPriority(Thread.MAX_PRIORITY);
        return t;
    });

    public RFBServer() {
        ngrokManager = new NgrokManager();
        clipboardManager = new ClipboardManager();
        inputLocker = new InputLocker();
        initializeResolutions();
        initializeUI();
        createSaveDirectory();
    }

    private void createSaveDirectory() {
        File dir = new File(savePath);
        if (!dir.exists()) {
            dir.mkdirs();
        }
    }

    private void initializeResolutions() {
        resolutions.put("Auto (Native)", "auto");
        resolutions.put("1280x720", "1280x720");
        resolutions.put("1366x768", "1366x768");
        resolutions.put("1600x900", "1600x900");
        resolutions.put("1920x1080", "1920x1080");
        resolutions.put("2560x1440", "2560x1440");
        resolutions.put("3840x2160", "3840x2160");
    }

    private void initializeUI() {
        setTitle("RFB Server - Ultra HD VNC + File Transfer + Chat + Auth + Ngrok");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setLayout(new BorderLayout(5, 5));

        Dimension screenSize = Toolkit.getDefaultToolkit().getScreenSize();

        JPanel topPanel = new JPanel(new GridLayout(5, 1, 5, 5));
        topPanel.setBackground(Color.WHITE);
        topPanel.setBorder(BorderFactory.createTitledBorder("🔒 Secure VNC Server"));

        // ROW 1: Basic Settings
        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 5));
        row1.add(new JLabel("Port:"));
        portField = new JTextField("5900", 5);
        row1.add(portField);

        row1.add(new JLabel("Quality:"));
        qualityField = new JTextField("10", 3);
        row1.add(qualityField);

        row1.add(new JLabel("Resolution:"));
        resolutionComboBox = new JComboBox<>(resolutions.keySet().toArray(new String[0]));
        resolutionComboBox.setSelectedItem("Auto (Native)");
        row1.add(resolutionComboBox);

        startButton = createButton("▶ START", new Color(76, 175, 80));
        startButton.addActionListener(e -> startServer());
        row1.add(startButton);

        stopButton = createButton("⬛ STOP", new Color(244, 67, 54));
        stopButton.setEnabled(false);
        stopButton.addActionListener(e -> stopServer());
        row1.add(stopButton);

        // ROW 2: Authentication
        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 5));

        enableAuthCheckBox = new JCheckBox("🔒 Enable Authentication", true);
        enableAuthCheckBox.addActionListener(e -> {
            authEnabled = enableAuthCheckBox.isSelected();
            passwordField.setEnabled(authEnabled);
        });
        row2.add(enableAuthCheckBox);

        row2.add(new JLabel("Password:"));
        passwordField = new JPasswordField(serverPassword, 15);
        passwordField.setToolTipText("VNC authentication password");
        row2.add(passwordField);

        JButton changePassBtn = createButton("Change", new Color(156, 39, 176));
        changePassBtn.addActionListener(e -> changePassword());
        row2.add(changePassBtn);

        // ROW 3: Ngrok Settings
        JPanel row3 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 5));

        useNgrokCheckBox = new JCheckBox("🌐 Use Ngrok (Access from Internet)", false);
        useNgrokCheckBox.setFont(new Font("Arial", Font.BOLD, 11));
        row3.add(useNgrokCheckBox);

        ngrokUrlLabel = new JLabel("Ngrok URL: Not started");
        ngrokUrlLabel.setForeground(new Color(100, 100, 100));
        ngrokUrlLabel.setFont(new Font("Consolas", Font.PLAIN, 11));
        row3.add(ngrokUrlLabel);

        copyUrlButton = createButton("📋 Copy", new Color(33, 150, 243));
        copyUrlButton.setEnabled(false);
        copyUrlButton.addActionListener(e -> copyNgrokUrl());
        row3.add(copyUrlButton);

        // ROW 4: File Path
        JPanel row4 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 5));
        row4.add(new JLabel("📁 Save Path:"));
        savePathField = new JTextField(savePath, 30);
        savePathField.setEditable(false);
        row4.add(savePathField);

        browseFolderButton = createButton("📂 Browse", new Color(33, 150, 243));
        browseFolderButton.addActionListener(e -> browseSaveFolder());
        row4.add(browseFolderButton);

        openFolderButton = createButton("🗂️ Open Folder", new Color(156, 39, 176));
        openFolderButton.addActionListener(e -> openSaveFolder());
        row4.add(openFolderButton);

        // ROW 5: Clipboard & Input Lock Status
        JPanel row5 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 5));

        syncClipboardCheckBox = new JCheckBox("📋 Sync Clipboard", false);
        syncClipboardCheckBox.setToolTipText("Đồng bộ clipboard giữa server và client");
        syncClipboardCheckBox.addActionListener(e -> toggleClipboardSync());
        row5.add(syncClipboardCheckBox);

        inputLockStatusLabel = new JLabel("");
        inputLockStatusLabel.setFont(new Font("Arial", Font.BOLD, 11));
        row5.add(inputLockStatusLabel);

        topPanel.add(row1);
        topPanel.add(row2);
        topPanel.add(row3);
        topPanel.add(row4);
        topPanel.add(row5);
        add(topPanel, BorderLayout.NORTH);

        JPanel centerPanel = new JPanel(new BorderLayout(5, 5));

        logArea = new JTextArea(15, 50);
        logArea.setEditable(false);
        logArea.setFont(new Font("Consolas", Font.PLAIN, 10));
        logArea.setBackground(new Color(250, 250, 250));
        JScrollPane scrollPane = new JScrollPane(logArea);

        centerPanel.add(scrollPane, BorderLayout.CENTER);

        chatPanel = new JPanel(new BorderLayout(5, 5));
        chatPanel.setPreferredSize(new Dimension(350, 0));
        chatPanel.setBorder(BorderFactory.createTitledBorder(
                BorderFactory.createLineBorder(new Color(255, 87, 34), 2),
                "💬 Chat with Clients",
                TitledBorder.LEFT,
                TitledBorder.TOP,
                new Font("Arial", Font.BOLD, 12),
                new Color(255, 87, 34)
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

        sendChatButton = createButton("Send", new Color(255, 87, 34));
        sendChatButton.setPreferredSize(new Dimension(70, 28));
        sendChatButton.setEnabled(false);
        sendChatButton.addActionListener(e -> sendChatMessage());

        chatInputPanel.add(chatInput, BorderLayout.CENTER);
        chatInputPanel.add(sendChatButton, BorderLayout.EAST);

        chatPanel.add(chatScroll, BorderLayout.CENTER);
        chatPanel.add(chatInputPanel, BorderLayout.SOUTH);

        centerPanel.add(chatPanel, BorderLayout.EAST);
        add(centerPanel, BorderLayout.CENTER);

        JPanel bottomPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 3));
        bottomPanel.setBackground(new Color(245, 245, 245));

        statusLabel = new JLabel("⚫ OFFLINE");
        statusLabel.setForeground(Color.RED);
        statusLabel.setFont(new Font("Arial", Font.BOLD, 11));
        bottomPanel.add(statusLabel);

        clientsLabel = new JLabel("Clients: 0");
        bottomPanel.add(clientsLabel);

        fpsLabel = new JLabel("FPS: 0");
        bottomPanel.add(fpsLabel);

        latencyLabel = new JLabel("Capture: 0ms");
        bottomPanel.add(latencyLabel);

        filesLabel = new JLabel("Files: 0");
        filesLabel.setForeground(new Color(33, 150, 243));
        bottomPanel.add(filesLabel);

        add(bottomPanel, BorderLayout.SOUTH);

        pack();
        setLocationRelativeTo(null);
        setVisible(true);

        addLog("🔒 Secure VNC Server Ready");
        addLog("📁 Files will be saved to: " + savePath);
        addLog("🔑 Default password: " + serverPassword);
        addLog("💡 Enable 'Use Ngrok' to access from anywhere!");
        addChatMessage("System", "Chat ready. Start server to enable chat.", new Color(100, 100, 100));
    }

    private void toggleClipboardSync() {
        if (syncClipboardCheckBox.isSelected()) {
            if (!serverRunning) {
                JOptionPane.showMessageDialog(this,
                        "Please start the server first!",
                        "Warning", JOptionPane.WARNING_MESSAGE);
                syncClipboardCheckBox.setSelected(false);
                return;
            }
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
            if (newContent != null && !clients.isEmpty()) {
                sendClipboardToClients(newContent);
            }
        });
        clipboardSyncTimer.start();

        addLog("📋 Clipboard sync enabled");
        addChatMessage("System", "Clipboard sync started", new Color(33, 150, 243));
    }

    private void stopClipboardSync() {
        if (clipboardSyncTimer != null) {
            clipboardSyncTimer.stop();
            clipboardSyncTimer = null;
        }
        addLog("📋 Clipboard sync disabled");
    }

    private void sendClipboardToClients(String content) {
        try {
            byte[] contentBytes = content.getBytes("UTF-8");
            for (ClientHandler client : clients) {
                try {
                    synchronized (client.out) {
                        client.out.writeByte(103); // Clipboard message type
                        client.out.writeInt(contentBytes.length);
                        client.out.write(contentBytes);
                        client.out.flush();
                    }
                } catch (Exception e) {
                    // Client disconnected
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    void receiveClipboardFromClient(String content) {
        clipboardManager.setClipboardText(content);
        addLog("📋 Clipboard updated from client");
    }

    // Nhận lệnh lock/unlock từ Client
    void handleInputLockCommand(boolean lock) {
        if (lock) {
            inputLocker.lock();
            SwingUtilities.invokeLater(() -> {
                inputLockStatusLabel.setText("🔒 INPUT LOCKED BY CLIENT");
                inputLockStatusLabel.setForeground(Color.RED);
            });
            addLog("🔒 Server input locked by client");
            addChatMessage("System", "Server input LOCKED by client", Color.RED);
        } else {
            inputLocker.unlock();
            SwingUtilities.invokeLater(() -> {
                inputLockStatusLabel.setText("");
            });
            addLog("🔓 Server input unlocked by client");
            addChatMessage("System", "Server input unlocked by client", new Color(76, 175, 80));
        }
    }

    private void copyNgrokUrl() {
        String url = ngrokManager.getFullAddress();
        if (url != null) {
            StringSelection selection = new StringSelection(url);
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            clipboard.setContents(selection, null);

            JOptionPane.showMessageDialog(this,
                    "Copied to clipboard!\n\n" +
                            "Share this with your client:\n" +
                            "Host: " + ngrokManager.getPublicUrl() + "\n" +
                            "Port: " + ngrokManager.getPublicPort(),
                    "Ngrok URL Copied",
                    JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private void changePassword() {
        JPasswordField pf1 = new JPasswordField(20);
        JPasswordField pf2 = new JPasswordField(20);

        JPanel panel = new JPanel(new GridLayout(2, 2, 5, 5));
        panel.add(new JLabel("New Password:"));
        panel.add(pf1);
        panel.add(new JLabel("Confirm:"));
        panel.add(pf2);

        int result = JOptionPane.showConfirmDialog(this, panel,
                "Change Server Password", JOptionPane.OK_CANCEL_OPTION);

        if (result == JOptionPane.OK_OPTION) {
            String pass1 = new String(pf1.getPassword());
            String pass2 = new String(pf2.getPassword());

            if (pass1.equals(pass2) && !pass1.isEmpty()) {
                serverPassword = pass1;
                passwordField.setText(pass1);
                addLog("🔐 Password changed successfully");
                addChatMessage("System", "Server password changed", new Color(156, 39, 176));
            } else {
                JOptionPane.showMessageDialog(this,
                        "Passwords don't match or empty!",
                        "Error", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private void sendChatMessage() {
        String message = chatInput.getText().trim();
        if (message.isEmpty() || !serverRunning || clients.isEmpty()) return;

        try {
            byte[] msgBytes = message.getBytes("UTF-8");

            for (ClientHandler client : clients) {
                client.sendChatMessage(msgBytes);
            }

            addChatMessage("You", message, new Color(255, 87, 34));
            chatInput.setText("");
        } catch (Exception e) {
            addChatMessage("System", "Failed to send message", Color.RED);
        }
    }

    void addChatMessage(String sender, String message, Color color) {
        SwingUtilities.invokeLater(() -> {
            String time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
            chatArea.append("[" + time + "] " + sender + ": " + message + "\n");
            chatArea.setCaretPosition(chatArea.getDocument().getLength());
        });
    }

    private void openSaveFolder() {
        try {
            File folder = new File(savePath);
            if (!folder.exists()) {
                folder.mkdirs();
            }

            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(folder);
                addLog("📂 Opened folder: " + savePath);
            } else {
                JOptionPane.showMessageDialog(this,
                        "Cannot open folder automatically.\nPath: " + savePath,
                        "Info", JOptionPane.INFORMATION_MESSAGE);
            }
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this,
                    "Failed to open folder: " + e.getMessage(),
                    "Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void browseSaveFolder() {
        JFileChooser chooser = new JFileChooser(savePath);
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            savePath = chooser.getSelectedFile().getAbsolutePath();
            savePathField.setText(savePath);
            createSaveDirectory();
            addLog("📁 Save path changed to: " + savePath);
        }
    }

    private JButton createButton(String text, Color color) {
        JButton btn = new JButton(text);
        btn.setBackground(color);
        btn.setForeground(Color.WHITE);
        btn.setFocusPainted(false);
        btn.setBorderPainted(false);
        btn.setFont(new Font("Arial", Font.BOLD, 9));
        return btn;
    }

    private void startServer() {
        new Thread(() -> {
            try {
                int port = Integer.parseInt(portField.getText());
                quality = Math.max(1, Math.min(10, Integer.parseInt(qualityField.getText())));
                currentResolution = resolutions.get(resolutionComboBox.getSelectedItem());

                serverPassword = new String(passwordField.getPassword());
                authEnabled = enableAuthCheckBox.isSelected();
                useNgrok = useNgrokCheckBox.isSelected();

                robot = new Robot();
                robot.setAutoDelay(0);
                robot.setAutoWaitForIdle(false);

                Dimension screenSize = Toolkit.getDefaultToolkit().getScreenSize();
                calculateVirtualResolution(screenSize.width, screenSize.height);

                sharedScreen = new BufferedImage(virtualWidth, virtualHeight, BufferedImage.TYPE_INT_RGB);
                sharedPixels = ((DataBufferInt) sharedScreen.getRaster().getDataBuffer()).getData();

                // Start local server
                serverSocket = new ServerSocket(port);
                serverSocket.setPerformancePreferences(0, 1, 0);

                serverRunning = true;

                SwingUtilities.invokeLater(() -> {
                    startButton.setEnabled(false);
                    stopButton.setEnabled(true);
                    chatInput.setEnabled(true);
                    sendChatButton.setEnabled(true);
                    portField.setEnabled(false);
                    qualityField.setEnabled(false);
                    resolutionComboBox.setEnabled(false);
                    enableAuthCheckBox.setEnabled(false);
                    passwordField.setEnabled(false);
                    useNgrokCheckBox.setEnabled(false);

                    statusLabel.setText("🟢 ONLINE - " + virtualWidth + "x" + virtualHeight);
                    statusLabel.setForeground(new Color(76, 175, 80));
                });

                addLog("🚀 Server started - " + virtualWidth + "x" + virtualHeight + " Q" + quality);
                addLog("🔒 Authentication: " + (authEnabled ? "ENABLED" : "DISABLED"));
                addLog("📡 Listening on port " + port);

                // Start ngrok if enabled
                if (useNgrok) {
                    addLog("🌐 Starting Ngrok tunnel...");
                    if (ngrokManager.startTunnel(port)) {
                        String ngrokUrl = ngrokManager.getFullAddress();
                        SwingUtilities.invokeLater(() -> {
                            ngrokUrlLabel.setText("Ngrok: " + ngrokUrl);
                            ngrokUrlLabel.setForeground(new Color(76, 175, 80));
                            copyUrlButton.setEnabled(true);
                        });
                        addLog("✅ Ngrok tunnel created: " + ngrokUrl);
                        addLog("📤 Share this address with clients!");
                        addChatMessage("System", "Ngrok active: " + ngrokUrl, new Color(76, 175, 80));
                    } else {
                        addLog("❌ Failed to start Ngrok! Make sure ngrok is installed.");
                        addLog("💡 Download from: https://ngrok.com/download");
                        SwingUtilities.invokeLater(() -> {
                            ngrokUrlLabel.setText("Ngrok: FAILED - Check logs");
                            ngrokUrlLabel.setForeground(Color.RED);
                        });
                    }
                } else {
                    addLog("💡 Local mode - Use your local IP to connect");
                }

                addChatMessage("System", "Server started. Waiting for clients...", new Color(76, 175, 80));

                startCaptureThread();
                new Thread(this::acceptConnections, "Accept").start();

            } catch (Exception e) {
                SwingUtilities.invokeLater(() ->
                        JOptionPane.showMessageDialog(this, "Error: " + e.getMessage())
                );
            }
        }).start();
    }

    private void startCaptureThread() {
        captureThread = new Thread(() -> {
            long targetFrameTime = 8_333_333L;
            Dimension screenSize = Toolkit.getDefaultToolkit().getScreenSize();

            while (serverRunning) {
                long start = System.nanoTime();

                try {
                    BufferedImage captured = robot.createScreenCapture(
                            new Rectangle(0, 0, screenSize.width, screenSize.height)
                    );

                    if (virtualWidth != screenSize.width || virtualHeight != screenSize.height) {
                        Graphics2D g = sharedScreen.createGraphics();

                        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                                RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                        g.setRenderingHint(RenderingHints.KEY_RENDERING,
                                RenderingHints.VALUE_RENDER_QUALITY);
                        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                                RenderingHints.VALUE_ANTIALIAS_ON);
                        g.setRenderingHint(RenderingHints.KEY_COLOR_RENDERING,
                                RenderingHints.VALUE_COLOR_RENDER_QUALITY);
                        g.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION,
                                RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);

                        g.drawImage(captured, 0, 0, virtualWidth, virtualHeight, null);
                        g.dispose();
                    } else {
                        int[] srcPixels = ((DataBufferInt) captured.getRaster().getDataBuffer()).getData();
                        System.arraycopy(srcPixels, 0, sharedPixels, 0, sharedPixels.length);
                    }

                    frameVersion.incrementAndGet();

                    long elapsed = System.nanoTime() - start;
                    long elapsedMs = elapsed / 1_000_000;

                    if (elapsedMs > 0) {
                        SwingUtilities.invokeLater(() ->
                                latencyLabel.setText("Capture: " + elapsedMs + "ms")
                        );
                    }

                    long sleep = targetFrameTime - elapsed;
                    if (sleep > 100_000) {
                        Thread.sleep(sleep / 1_000_000, (int)(sleep % 1_000_000));
                    }

                } catch (Exception e) {
                    if (serverRunning) e.printStackTrace();
                }
            }
        }, "ScreenCapture");
        captureThread.setPriority(Thread.MAX_PRIORITY);
        captureThread.start();
    }

    private void calculateVirtualResolution(int screenWidth, int screenHeight) {
        if ("auto".equals(currentResolution)) {
            virtualWidth = screenWidth;
            virtualHeight = screenHeight;
        } else {
            String[] parts = currentResolution.split("x");
            virtualWidth = Integer.parseInt(parts[0]);
            virtualHeight = Integer.parseInt(parts[1]);
        }
    }

    private void stopServer() {
        serverRunning = false;

        // Stop clipboard sync
        stopClipboardSync();
        syncClipboardCheckBox.setSelected(false);

        // Unlock input
        if (inputLocker.isLocked()) {
            inputLocker.unlock();
            inputLockStatusLabel.setText("");
        }

        // Stop ngrok
        if (useNgrok && ngrokManager.isRunning()) {
            ngrokManager.stopTunnel();
            addLog("🌐 Ngrok tunnel stopped");
            SwingUtilities.invokeLater(() -> {
                ngrokUrlLabel.setText("Ngrok URL: Not started");
                ngrokUrlLabel.setForeground(new Color(100, 100, 100));
                copyUrlButton.setEnabled(false);
            });
        }

        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {}

        for (ClientHandler client : clients) {
            client.cleanup();
        }
        clients.clear();

        startButton.setEnabled(true);
        stopButton.setEnabled(false);
        chatInput.setEnabled(false);
        sendChatButton.setEnabled(false);
        portField.setEnabled(true);
        qualityField.setEnabled(true);
        resolutionComboBox.setEnabled(true);
        enableAuthCheckBox.setEnabled(true);
        passwordField.setEnabled(authEnabled);
        useNgrokCheckBox.setEnabled(true);

        statusLabel.setText("⚫ OFFLINE");
        statusLabel.setForeground(Color.RED);

        activeClients.set(0);
        clientsLabel.setText("Clients: 0");
        fpsLabel.setText("FPS: 0");

        addLog("🛑 Server stopped");
        addChatMessage("System", "Server stopped", Color.RED);
    }

    private void acceptConnections() {
        while (serverRunning) {
            try {
                Socket socket = serverSocket.accept();
                socket.setTcpNoDelay(true);
                socket.setSendBufferSize(4 * 1024 * 1024);
                socket.setReceiveBufferSize(256 * 1024);
                socket.setKeepAlive(true);
                socket.setTrafficClass(0x10);

                int count = activeClients.incrementAndGet();
                String ip = socket.getInetAddress().getHostAddress();
                SwingUtilities.invokeLater(() -> clientsLabel.setText("Clients: " + count));
                addLog("🔌 Connection from: " + ip);

                ClientHandler client = new ClientHandler(socket, ip, this);
                clients.add(client);
                client.setServer(this);
                client.start();
            } catch (IOException e) {
                if (serverRunning) addLog("⚠ Accept error");
            }
        }
    }

    void addLog(String msg) {
        SwingUtilities.invokeLater(() -> {
            String time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
            logArea.append("[" + time + "] " + msg + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    Point scaleMouseCoordinates(int x, int y) {
        Dimension screenSize = Toolkit.getDefaultToolkit().getScreenSize();
        double scaleX = (double) screenSize.width / virtualWidth;
        double scaleY = (double) screenSize.height / virtualHeight;
        return new Point(
                Math.max(0, Math.min((int)(x * scaleX), screenSize.width - 1)),
                Math.max(0, Math.min((int)(y * scaleY), screenSize.height - 1))
        );
    }

    public static void main(String[] args) {
        System.setProperty("sun.java2d.opengl", "true");
        System.setProperty("sun.java2d.d3d", "true");
        System.setProperty("sun.java2d.accthreshold", "0");

        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception e) {}

        SwingUtilities.invokeLater(() -> new RFBServer());
    }
}