package client;

import javax.swing.*;
import java.awt.datatransfer.DataFlavor;
import java.io.File;
import java.util.List;

public class FileTransferHandler extends TransferHandler {
    private RFBClient client;

    public void setClient(RFBClient client) {
        this.client = client;
    }

    @Override
    public boolean canImport(TransferSupport support) {
        return client != null && client.connected && !client.fileTransferInProgress.get() &&
                support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
    }

    @Override
    public boolean importData(TransferSupport support) {
        if (!canImport(support)) return false;

        try {
            java.awt.datatransfer.Transferable transferable = support.getTransferable();
            java.util.List<File> files = (List<File>) transferable.getTransferData(
                    DataFlavor.javaFileListFlavor);

            if (!files.isEmpty()) {
                client.sendFile(files.get(0));
                return true;
            }
        } catch (Exception e) {
            JOptionPane.showMessageDialog(client,
                    "Failed to receive dropped file: " + e.getMessage(),
                    "Error", JOptionPane.ERROR_MESSAGE);
        }
        return false;
    }
}