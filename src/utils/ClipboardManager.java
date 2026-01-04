package utils;

import java.awt.*;
import java.awt.datatransfer.*;
import java.io.IOException;

public class ClipboardManager implements ClipboardOwner {
    private String lastClipboardContent = "";
    private final Clipboard systemClipboard;

    public ClipboardManager() {
        systemClipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
    }

    /**
     * Lấy nội dung clipboard hiện tại
     */
    public String getClipboardText() {
        try {
            Transferable contents = systemClipboard.getContents(null);
            if (contents != null && contents.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                String text = (String) contents.getTransferData(DataFlavor.stringFlavor);
                return text;
            }
        } catch (Exception e) {
            // Ignore
        }
        return null;
    }

    /**
     * Set nội dung clipboard
     */
    public void setClipboardText(String text) {
        if (text == null || text.isEmpty()) return;

        try {
            StringSelection selection = new StringSelection(text);
            systemClipboard.setContents(selection, this);
            lastClipboardContent = text;
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /**
     * Kiểm tra clipboard có thay đổi không
     */
    public boolean hasClipboardChanged() {
        String current = getClipboardText();
        if (current == null) return false;

        boolean changed = !current.equals(lastClipboardContent);
        if (changed) {
            lastClipboardContent = current;
        }
        return changed;
    }

    /**
     * Lấy nội dung mới của clipboard (nếu có thay đổi)
     */
    public String getNewClipboardContent() {
        if (hasClipboardChanged()) {
            return lastClipboardContent;
        }
        return null;
    }

    @Override
    public void lostOwnership(Clipboard clipboard, Transferable contents) {
        // Do nothing
    }
}