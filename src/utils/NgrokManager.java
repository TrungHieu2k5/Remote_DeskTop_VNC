package utils;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.*;

public class NgrokManager {
    private Process ngrokProcess;
    private String publicUrl;
    private int publicPort;
    private boolean running = false;

    private static final String NGROK_API = "http://localhost:4040/api/tunnels";
    private static final String NGROK_AUTHTOKEN = "25doEGQpyYaLAs3Emv7EOkXwtwO_6mDsxgrqnmYswA76jwmxz";

    /**
     * Khởi động ngrok tunnel
     * @param localPort Port local cần expose
     * @return true nếu thành công
     */
    public boolean startTunnel(int localPort) {
        try {
            // Kiểm tra ngrok có tồn tại không
            String ngrokPath = findNgrokExecutable();
            if (ngrokPath == null) {
                throw new IOException("Ngrok executable not found! Please install ngrok.");
            }

            // Cấu hình authtoken trước khi chạy (nếu chưa có)
            configureAuthToken(ngrokPath);

            // Chạy ngrok process
            ProcessBuilder pb = new ProcessBuilder(ngrokPath, "tcp", String.valueOf(localPort));
            pb.redirectErrorStream(true);
            ngrokProcess = pb.start();

            // Đọc output để debug (optional)
            startOutputReader();

            // Đợi ngrok khởi động (khoảng 3-4 giây)
            Thread.sleep(4000);

            // Lấy thông tin public URL từ ngrok API
            if (fetchTunnelInfo()) {
                running = true;
                return true;
            }

            return false;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    /**
     * Cấu hình authtoken cho ngrok (chỉ chạy 1 lần)
     */
    private void configureAuthToken(String ngrokPath) {
        try {
            // Kiểm tra xem đã có authtoken chưa
            File configFile = getConfigFile();
            if (configFile.exists()) {
                String content = new String(Files.readAllBytes(configFile.toPath()));
                if (content.contains("authtoken")) {
                    // Đã có authtoken rồi, skip
                    return;
                }
            }

            // Chạy lệnh config authtoken
            ProcessBuilder pb = new ProcessBuilder(ngrokPath, "authtoken", NGROK_AUTHTOKEN);
            Process p = pb.start();
            p.waitFor();

            System.out.println("✅ Ngrok authtoken configured successfully!");
        } catch (Exception e) {
            System.err.println("⚠ Warning: Could not configure authtoken automatically");
            e.printStackTrace();
        }
    }

    /**
     * Lấy file config của ngrok
     */
    private File getConfigFile() {
        String home = System.getProperty("user.home");
        String os = System.getProperty("os.name").toLowerCase();

        if (os.contains("win")) {
            return new File(home + "\\AppData\\Local\\ngrok\\ngrok.yml");
        } else if (os.contains("mac")) {
            return new File(home + "/Library/Application Support/ngrok/ngrok.yml");
        } else {
            return new File(home + "/.ngrok2/ngrok.yml");
        }
    }

    /**
     * Đọc output của ngrok process (để debug)
     */
    private void startOutputReader() {
        new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(ngrokProcess.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    System.out.println("[Ngrok] " + line);
                }
            } catch (Exception e) {
                // Ignore
            }
        }).start();
    }

    /**
     * Lấy thông tin tunnel từ ngrok API
     */
    private boolean fetchTunnelInfo() {
        // Thử lấy tunnel info nhiều lần (tối đa 10 lần)
        for (int attempt = 0; attempt < 10; attempt++) {
            try {
                URL url = new URL(NGROK_API);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);

                int responseCode = conn.getResponseCode();
                if (responseCode == 200) {
                    BufferedReader in = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = in.readLine()) != null) {
                        response.append(line);
                    }
                    in.close();

                    // Parse JSON response
                    JsonObject json = JsonParser.parseString(response.toString()).getAsJsonObject();
                    if (json.has("tunnels") && json.getAsJsonArray("tunnels").size() > 0) {
                        JsonObject tunnel = json.getAsJsonArray("tunnels").get(0).getAsJsonObject();
                        String fullUrl = tunnel.get("public_url").getAsString();

                        // Parse URL: tcp://0.tcp.ngrok.io:12345
                        parsePublicUrl(fullUrl);
                        return true;
                    }
                }

                // Chờ 1 giây rồi thử lại
                Thread.sleep(1000);
            } catch (Exception e) {
                // Thử lại
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ie) {
                    break;
                }
            }
        }

        return false;
    }

    /**
     * Parse public URL từ ngrok
     * Ví dụ: tcp://2.tcp.ngrok.io:19876 -> host: 2.tcp.ngrok.io, port: 19876
     */
    private void parsePublicUrl(String fullUrl) {
        try {
            // Remove "tcp://"
            String urlWithoutProtocol = fullUrl.replace("tcp://", "");

            // Split host:port
            String[] parts = urlWithoutProtocol.split(":");
            if (parts.length == 2) {
                publicUrl = parts[0];
                publicPort = Integer.parseInt(parts[1]);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /**
     * Tìm ngrok executable
     * Tự động tìm trong: current dir, system PATH, common locations
     */
    private String findNgrokExecutable() {
        String os = System.getProperty("os.name").toLowerCase();
        String ngrokName = os.contains("win") ? "ngrok.exe" : "ngrok";

        // 1. Kiểm tra trong thư mục hiện tại
        File currentDir = new File(ngrokName);
        if (currentDir.exists() && currentDir.canExecute()) {
            return currentDir.getAbsolutePath();
        }

        // 2. Kiểm tra trong thư mục bin/
        File binDir = new File("bin/" + ngrokName);
        if (binDir.exists() && binDir.canExecute()) {
            return binDir.getAbsolutePath();
        }

        // 3. Kiểm tra trong PATH (chỉ trả về tên, để OS tự tìm)
        try {
            Process p = Runtime.getRuntime().exec(new String[]{ngrokName, "version"});
            p.waitFor();
            if (p.exitValue() == 0) {
                return ngrokName; // Có trong PATH
            }
        } catch (Exception e) {
            // Không tìm thấy trong PATH
        }

        // 4. Kiểm tra common locations
        String[] commonPaths = {
                System.getProperty("user.home") + "/ngrok/" + ngrokName,
                System.getProperty("user.home") + "/bin/" + ngrokName,
                "/usr/local/bin/" + ngrokName,
                "/usr/bin/" + ngrokName,
                "C:/ngrok/" + ngrokName,
                "C:/Program Files/ngrok/" + ngrokName,
                System.getProperty("user.home") + "/Downloads/" + ngrokName
        };

        for (String path : commonPaths) {
            File f = new File(path);
            if (f.exists() && f.canExecute()) {
                return f.getAbsolutePath();
            }
        }

        return null;
    }

    /**
     * Dừng ngrok tunnel
     */
    public void stopTunnel() {
        if (ngrokProcess != null && ngrokProcess.isAlive()) {
            ngrokProcess.destroy();
            try {
                ngrokProcess.waitFor();
            } catch (InterruptedException e) {
                ngrokProcess.destroyForcibly();
            }
        }
        running = false;
        publicUrl = null;
        publicPort = 0;
    }

    /**
     * Kiểm tra ngrok có đang chạy không
     */
    public boolean isRunning() {
        return running && ngrokProcess != null && ngrokProcess.isAlive();
    }

    /**
     * Lấy public URL (host)
     * Ví dụ: "2.tcp.ngrok.io"
     */
    public String getPublicUrl() {
        return publicUrl;
    }

    /**
     * Lấy public port
     * Ví dụ: 19876
     */
    public int getPublicPort() {
        return publicPort;
    }

    /**
     * Lấy full address để hiển thị
     * Ví dụ: "2.tcp.ngrok.io:19876"
     */
    public String getFullAddress() {
        if (publicUrl != null && publicPort > 0) {
            return publicUrl + ":" + publicPort;
        }
        return null;
    }

    /**
     * Refresh tunnel info (nếu cần update)
     */
    public boolean refreshTunnelInfo() {
        return fetchTunnelInfo();
    }
}