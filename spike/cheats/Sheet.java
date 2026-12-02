// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// Contact sheet of CheatDrive's shots: each shot's message line and status bar, labeled.
// Usage: java spike/cheats/Sheet.java <shots dir> <out.png>
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Arrays;
import javax.imageio.ImageIO;

public class Sheet {
    public static void main(String[] a) throws Exception {
        File[] fs = new File(a[0]).listFiles((d, n) -> n.endsWith(".png"));
        Arrays.sort(fs);
        BufferedImage sheet = new BufferedImage(1500, 80 * fs.length, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sheet.createGraphics();
        for (int i = 0; i < fs.length; i++) {
            BufferedImage im = ImageIO.read(fs[i]);
            int y = 80 * i;
            g.setColor(Color.YELLOW);
            g.drawString(fs[i].getName().replace(".png", ""), 4, y + 40);
            g.drawImage(im.getSubimage(95, 35, 905, 35), 150, y + 2, 604, 23, null);
            g.drawImage(im.getSubimage(95, 762, 1388, 138), 760, y + 3, 694, 69, null);
        }
        ImageIO.write(sheet, "png", new File(a[1]));
    }
}
