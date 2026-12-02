/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.doom.headless;

import com.doom.common.GameplayOptions;
import com.doom.common.ISessionRunner;
import org.junit.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

import static com.doom.headless.MouselookEngineIT.newConfigDir;
import static com.doom.headless.MouselookEngineIT.newRunner;
import static com.doom.headless.MouselookEngineIT.player;
import static com.doom.headless.MouselookEngineIT.waitTics;
import static com.doom.headless.MouselookEngineIT.wadPath;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Integration test: the frames sent to the browser carry the palette the game has set, so the red
 * damage flash, the gold pickup flash and the radiation suit's green tint show, in a real engine
 * (the shareware DOOM1.WAD, E1M1). Each is set on the player as the game would (damagecount,
 * bonuscount, the suit's power), then the encoded frame's colors are compared with a plain one.
 *
 * <pre>
 *   cd headless-renderer
 *   mvn test -Dtest=PaletteEngineIT
 * </pre>
 */
public class PaletteEngineIT {

    private static final int PW_IRONFEET = 3;

    /** The encoded frame's mean red, green and blue (0-255). */
    private static double[] meanRgb(ISessionRunner r) throws Exception {
        int seq = r.getFrameSeq();
        byte[] bytes = r.waitForNextFrame(seq, 2000);
        assertNotNull("a frame", bytes);
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
        assertNotNull("a frame the JDK can decode (" + r.getFrameContentType() + ")", img);
        double[] sum = new double[3];
        int n = 0;
        for (int y = 0; y < img.getHeight(); y += 2) {
            for (int x = 0; x < img.getWidth(); x += 2) {
                int rgb = img.getRGB(x, y);
                sum[0] += (rgb >> 16) & 0xff;
                sum[1] += (rgb >> 8) & 0xff;
                sum[2] += rgb & 0xff;
                n++;
            }
        }
        return new double[] {sum[0] / n, sum[1] / n, sum[2] / n};
    }

    private static void set(Object o, String field, int value) throws Exception {
        java.lang.reflect.Field f = o.getClass().getField(field);
        f.setInt(o, value);
    }

    private static void setPower(Object player, int power, int value) throws Exception {
        ((int[]) player.getClass().getField("powers").get(player))[power] = value;
    }

    private static String fmt(double[] c) {
        return String.format("(%.1f, %.1f, %.1f)", c[0], c[1], c[2]);
    }

    @Test
    public void framesCarryTheDamagePickupAndRadiationSuitPalettes() throws Exception {
        String wad = wadPath();
        ISessionRunner r = newRunner();
        r.setGameplayOptions(new GameplayOptions(true, true));
        r.start(wad, newConfigDir("doom-it-palette"), 640, 400, 1, 1, 2);
        try {
            waitTics(r, 35);
            Object pl = player(r, 0);
            double[] plain = meanRgb(r);

            // Damage: the red palettes (a hit's damagecount, here the most a hit gives)
            set(pl, "damagecount", 100);
            waitTics(r, 2);
            double[] hurt = meanRgb(r);
            set(pl, "damagecount", 0);
            assertTrue("damage turns the frame red: " + fmt(plain) + " -> " + fmt(hurt),
                    hurt[0] / (hurt[1] + 1) > 1.5 * plain[0] / (plain[1] + 1));

            // A pickup: the gold palettes
            waitTics(r, 3);
            set(pl, "bonuscount", 30);
            waitTics(r, 2);
            double[] bonus = meanRgb(r);
            set(pl, "bonuscount", 0);
            assertTrue("a pickup turns the frame gold: " + fmt(plain) + " -> " + fmt(bonus),
                    (bonus[0] + bonus[1]) / (bonus[2] + 1) > 1.15 * (plain[0] + plain[1]) / (plain[2] + 1));

            // The radiation suit: the green palette
            waitTics(r, 3);
            setPower(pl, PW_IRONFEET, 35 * 30);
            waitTics(r, 2);
            double[] suit = meanRgb(r);
            setPower(pl, PW_IRONFEET, 0);
            assertTrue("the radiation suit turns the frame green: " + fmt(plain) + " -> " + fmt(suit),
                    suit[1] / (suit[0] + 1) > 1.15 * plain[1] / (plain[0] + 1));

            // And back to the plain palette
            waitTics(r, 3);
            double[] after = meanRgb(r);
            assertTrue("the plain palette comes back: " + fmt(plain) + " -> " + fmt(after),
                    Math.abs(after[0] / (after[1] + 1) - plain[0] / (plain[1] + 1)) < 0.2);
        } finally {
            r.stop();
        }
    }
}
