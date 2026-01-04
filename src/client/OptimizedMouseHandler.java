package client;

import javax.swing.*;
import java.awt.event.*;
import java.util.concurrent.ConcurrentLinkedQueue;

public class OptimizedMouseHandler extends MouseAdapter {
    private RFBClient client;
    private int currentButtons = 0;
    private long lastMoveTime = 0;
    private static final long MOVE_THROTTLE_MS = 3;

    public void setClient(RFBClient client) {
        this.client = client;
    }

    @Override
    public void mousePressed(MouseEvent e) {
        if (client != null && client.canvas != null) {
            client.canvas.requestFocus();
        }
        if (e.isControlDown()) return;
        updateButtons(e, true);
        sendMouse(e.getX(), e.getY(), currentButtons);
    }

    @Override
    public void mouseReleased(MouseEvent e) {
        if (e.isControlDown()) return;
        updateButtons(e, false);
        sendMouse(e.getX(), e.getY(), currentButtons);
    }

    @Override
    public void mouseMoved(MouseEvent e) {
        long now = System.currentTimeMillis();
        // Nếu chưa đủ 3ms kể từ lần gửi trước thì BỎ QUA, không gửi.
        if (now - lastMoveTime >= MOVE_THROTTLE_MS) {
            sendMouse(e.getX(), e.getY(), currentButtons);
            lastMoveTime = now;
        }
    }

    @Override
    public void mouseDragged(MouseEvent e) {
        sendMouse(e.getX(), e.getY(), currentButtons);
    }

    @Override
    public void mouseWheelMoved(MouseWheelEvent e) {
        if (client == null) return;

        if (e.isControlDown()) {
            client.currentViewMode = client.VIEW_CUSTOM_ZOOM;
            client.viewModeComboBox.setSelectedItem(client.VIEW_CUSTOM_ZOOM);
            client.zoomSlider.setEnabled(true);
            int rotation = e.getWheelRotation();
            int newValue = client.zoomSlider.getValue() - (rotation * 10);
            newValue = Math.max(25, Math.min(200, newValue));
            client.zoomSlider.setValue(newValue);
            client.zoomLevel = newValue / 100.0;
            client.updateCanvasSize();
            return;
        }

        int scrollMask = e.getWheelRotation() < 0 ? 0x8 : 0x10;
        sendMouse(e.getX(), e.getY(), currentButtons | scrollMask);
        new Thread(() -> {
            try {
                Thread.sleep(30);
                sendMouse(e.getX(), e.getY(), currentButtons);
            } catch (InterruptedException ex) {}
        }).start();
    }

    private void updateButtons(MouseEvent e, boolean pressed) {
        int mask = 0;
        if (SwingUtilities.isLeftMouseButton(e)) mask = 0x1;
        else if (SwingUtilities.isMiddleMouseButton(e)) mask = 0x2;
        else if (SwingUtilities.isRightMouseButton(e)) mask = 0x4;
        if (pressed) currentButtons |= mask;
        else currentButtons &= ~mask;
    }

    private void sendMouse(int x, int y, int buttons) {
        if (client == null || !client.connected) return;

        int serverX = (int) (x / client.zoomLevel);
        int serverY = (int) (y / client.zoomLevel);
        // Đẩy lệnh vào hàng đợi (Queue) để gửi bất đồng bộ
        client.inputQueue.offer(() -> {
            synchronized (client.out) {
                try {
                    client.out.writeByte(5);
                    client.out.writeByte(buttons);
                    client.out.writeShort(Math.max(0, Math.min(serverX, client.serverWidth - 1)));
                    client.out.writeShort(Math.max(0, Math.min(serverY, client.serverHeight - 1)));
                    client.out.flush();
                } catch (Exception ex) {
                    client.disconnect();
                }
            }
        });
    }
}