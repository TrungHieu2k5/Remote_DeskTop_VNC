package utils;

import java.awt.*;
import java.awt.event.*;

/**
 * InputLocker - Khóa input (chuột + phím) tại máy chủ
 * Sử dụng phương pháp đơn giản không cần JNA
 */
public class InputLocker {
    private boolean locked = false;
    private Robot robot;
    private Thread lockThread;
    private volatile boolean lockThreadRunning = false;
    private Point lockPosition;

    public InputLocker() {
        try {
            robot = new Robot();
        } catch (AWTException e) {
            e.printStackTrace();
        }
    }

    /**
     * Khóa input (chuột + phím)
     */
    public void lock() {
        if (locked || robot == null) return;
        locked = true;

        // Lưu vị trí chuột hiện tại
        lockPosition = MouseInfo.getPointerInfo().getLocation();

        // Khóa chuột tại vị trí hiện tại
        lockThreadRunning = true;
        lockThread = new Thread(() -> {
            while (lockThreadRunning) {
                try {
                    // Liên tục đưa chuột về vị trí lock
                    Point currentPos = MouseInfo.getPointerInfo().getLocation();
                    if (!currentPos.equals(lockPosition)) {
                        robot.mouseMove(lockPosition.x, lockPosition.y);
                    }

                    Thread.sleep(5); // Check mỗi 5ms
                } catch (Exception e) {
                    break;
                }
            }
        }, "InputLocker");

        lockThread.setDaemon(true);
        lockThread.setPriority(Thread.MAX_PRIORITY);
        lockThread.start();

        System.out.println("Input locked - Mouse fixed at position: " + lockPosition);
    }

    /**
     * Mở khóa input
     */
    public void unlock() {
        if (!locked) return;
        locked = false;
        lockThreadRunning = false;

        if (lockThread != null) {
            lockThread.interrupt();
            try {
                lockThread.join(100);
            } catch (InterruptedException e) {
                // Ignore
            }
        }

        System.out.println("Input unlocked");
    }

    /**
     * Kiểm tra trạng thái khóa
     */
    public boolean isLocked() {
        return locked;
    }

    /**
     * Toggle lock/unlock
     */
    public void toggle() {
        if (locked) {
            unlock();
        } else {
            lock();
        }
    }
}