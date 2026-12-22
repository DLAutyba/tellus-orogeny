package dev.tellus.engine;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;

/** Debug: two images side by side with labels. Usage: SideBySide left right out [labelLeft labelRight] */
public final class SideBySide {
    public static void main(String[] a) throws Exception {
        BufferedImage l = ImageIO.read(new File(a[0])), r = ImageIO.read(new File(a[1]));
        int gap = 8, h = Math.max(l.getHeight(), r.getHeight());
        BufferedImage out = new BufferedImage(l.getWidth() + gap + r.getWidth(), h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, out.getWidth(), h);
        g.drawImage(l, 0, 0, null);
        g.drawImage(r, l.getWidth() + gap, 0, null);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 22));
        String[] lab = {a.length > 3 ? a[3] : "before", a.length > 4 ? a[4] : "after"};
        int[] xs = {10, l.getWidth() + gap + 10};
        for (int i = 0; i < 2; i++) {
            g.setColor(new Color(0, 0, 0, 150));
            g.fillRect(xs[i] - 4, 6, g.getFontMetrics().stringWidth(lab[i]) + 8, 28);
            g.setColor(Color.WHITE);
            g.drawString(lab[i], xs[i], 28);
        }
        ImageIO.write(out, "png", new File(a[2]));
    }
}
