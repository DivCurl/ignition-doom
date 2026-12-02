// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later; see LICENSE.
//
// How much two shots' game views differ (mean absolute difference per channel, 0-255).
// Usage: java spike/cheats/Diff.java <a.png> <b.png>
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

public class Diff {
    public static void main(String[] a) throws Exception {
        BufferedImage x = ImageIO.read(new File(a[0])), y = ImageIO.read(new File(a[1]));
        long sum = 0, n = 0;
        for (int j = 80; j < 760; j += 2) for (int i = 100; i < 1480; i += 2) {
            int p = x.getRGB(i, j), q = y.getRGB(i, j);
            for (int s = 0; s < 24; s += 8) sum += Math.abs(((p >> s) & 255) - ((q >> s) & 255));
            n += 3;
        }
        System.out.printf("%s vs %s: %.1f%n", new File(a[0]).getName(), new File(a[1]).getName(), (double) sum / n);
    }
}
