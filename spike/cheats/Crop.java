// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// The message lines of several shots, stacked (IDMYPOS's position before and after moving).
// Usage: java spike/cheats/Crop.java <out.png> <shot.png>...
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

public class Crop {
    public static void main(String[] a) throws Exception {
        BufferedImage out = new BufferedImage(1388, 36 * (a.length - 1), BufferedImage.TYPE_INT_RGB);
        for (int i = 1; i < a.length; i++) {
            out.getGraphics().drawImage(ImageIO.read(new File(a[i])).getSubimage(95, 35, 1388, 36), 0, 36 * (i - 1), null);
        }
        ImageIO.write(out, "png", new File(a[0]));
    }
}
