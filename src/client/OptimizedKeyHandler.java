package client;

import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;

public class OptimizedKeyHandler extends KeyAdapter {
    private RFBClient client;

    public void setClient(RFBClient client) {
        this.client = client;
    }

    @Override
    public void keyPressed(KeyEvent e) {
        if (client == null || !client.connected) return;
        int rfbKey = translateAWTKeyToRFB(e);
        if (rfbKey != 0) sendKey(rfbKey, true);
    }

    @Override
    public void keyReleased(KeyEvent e) {
        if (client == null || !client.connected) return;
        int rfbKey = translateAWTKeyToRFB(e);
        if (rfbKey != 0) sendKey(rfbKey, false);
    }

    private void sendKey(int key, boolean down) {
        if (client == null) return;

        client.inputQueue.offer(() -> {
            synchronized (client.out) {
                try {
                    client.out.writeByte(4);
                    client.out.writeByte(down ? 1 : 0);
                    client.out.writeShort(0);
                    client.out.writeInt(key);
                    client.out.flush();
                } catch (Exception e) {
                    client.disconnect();
                }
            }
        });
    }

    private int translateAWTKeyToRFB(KeyEvent e) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.VK_BACK_SPACE: return 0xFF08;
            case KeyEvent.VK_TAB: return 0xFF09;
            case KeyEvent.VK_ENTER: return 0xFF0D;
            case KeyEvent.VK_ESCAPE: return 0xFF1B;
            case KeyEvent.VK_HOME: return 0xFF50;
            case KeyEvent.VK_LEFT: return 0xFF51;
            case KeyEvent.VK_UP: return 0xFF52;
            case KeyEvent.VK_RIGHT: return 0xFF53;
            case KeyEvent.VK_DOWN: return 0xFF54;
            case KeyEvent.VK_PAGE_UP: return 0xFF55;
            case KeyEvent.VK_PAGE_DOWN: return 0xFF56;
            case KeyEvent.VK_END: return 0xFF57;
            case KeyEvent.VK_INSERT: return 0xFF63;
            case KeyEvent.VK_DELETE: return 0xFFFF;
            case KeyEvent.VK_SHIFT: return 0xFFE1;
            case KeyEvent.VK_CONTROL: return 0xFFE3;
            case KeyEvent.VK_ALT: return 0xFFE9;
            case KeyEvent.VK_META: return 0xFFE7;
            case KeyEvent.VK_SPACE: return 0x0020;
        }

        if (code >= KeyEvent.VK_F1 && code <= KeyEvent.VK_F12) {
            return 0xFFBE + (code - KeyEvent.VK_F1);
        }

        if (code >= KeyEvent.VK_A && code <= KeyEvent.VK_Z) {
            return e.isShiftDown() ? ('A' + (code - KeyEvent.VK_A)) : ('a' + (code - KeyEvent.VK_A));
        }

        if (code >= KeyEvent.VK_0 && code <= KeyEvent.VK_9) {
            return '0' + (code - KeyEvent.VK_0);
        }

        char ch = e.getKeyChar();
        if (ch != KeyEvent.CHAR_UNDEFINED && !Character.isISOControl(ch)) {
            return ch;
        }

        return 0;
    }
}