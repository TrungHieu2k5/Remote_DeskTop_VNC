package client;

import javax.swing.*;
import java.awt.*;
import java.awt.image.VolatileImage;

public class ClientCanvas extends JPanel {
    private RFBClient client;

    public ClientCanvas() {
        setDoubleBuffered(false);
    }

    public void setClient(RFBClient client) {
        this.client = client;
    }

    @Override
    public void paintComponent(Graphics g) {
        super.paintComponent(g);

        if (client != null && client.screenImage != null && client.frameReady) {
            Graphics2D g2d = (Graphics2D) g;

            if (client.volatileImage != null) {
                int validationResult = client.volatileImage.validate(getGraphicsConfiguration());
                if (validationResult == VolatileImage.IMAGE_INCOMPATIBLE) {
                    client.recreateVolatileImage();
                }
            }

            if (client.volatileImage != null && !client.volatileImage.contentsLost()) {
                Graphics2D vg = client.volatileImage.createGraphics();
                vg.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                vg.setRenderingHint(RenderingHints.KEY_RENDERING,
                        RenderingHints.VALUE_RENDER_QUALITY);
                vg.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON);
                vg.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION,
                        RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);

                int displayWidth = (int) (client.serverWidth * client.zoomLevel);
                int displayHeight = (int) (client.serverHeight * client.zoomLevel);

                vg.drawImage(client.screenImage, 0, 0, displayWidth, displayHeight, null);
                vg.dispose();
                g2d.drawImage(client.volatileImage, 0, 0, null);
            } else {
                g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g2d.setRenderingHint(RenderingHints.KEY_RENDERING,
                        RenderingHints.VALUE_RENDER_QUALITY);

                int displayWidth = (int) (client.serverWidth * client.zoomLevel);
                int displayHeight = (int) (client.serverHeight * client.zoomLevel);

                g2d.drawImage(client.screenImage, 0, 0, displayWidth, displayHeight, null);
            }

        } else {
            Graphics2D g2d = (Graphics2D) g;
            g2d.setColor(new Color(45, 45, 48));
            g2d.fillRect(0, 0, getWidth(), getHeight());

            g2d.setColor(new Color(200, 200, 200));
            g2d.setFont(new Font("Arial", Font.BOLD, 32));
            String msg = "NOT CONNECTED";
            FontMetrics fm = g2d.getFontMetrics();
            g2d.drawString(msg, (getWidth() - fm.stringWidth(msg)) / 2, getHeight() / 2);

            g2d.setFont(new Font("Arial", Font.PLAIN, 14));
            g2d.setColor(new Color(150, 150, 150));
            String hint = "Enter server address and click CONNECT";
            fm = g2d.getFontMetrics();
            g2d.drawString(hint, (getWidth() - fm.stringWidth(hint)) / 2, getHeight() / 2 + 40);
        }
    }
}