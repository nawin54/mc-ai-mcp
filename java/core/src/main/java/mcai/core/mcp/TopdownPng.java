package mcai.core.mcp;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import javax.imageio.ImageIO;

/** Height-shaded top-down PNG preview rendered from the compact heightmap lines. */
public final class TopdownPng {
    private static final int SCALE = 8;

    private TopdownPng() {}

    public static String renderBase64(List<String> lines) throws IOException {
        int rows = lines.size();
        int cols = rows == 0 ? 0 : lines.get(0).length() / 2;
        if (cols == 0) throw new IOException("empty heightmap");
        int[][] h = new int[rows][cols];
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (int z = 0; z < rows; z++) {
            String line = lines.get(z);
            for (int x = 0; x < cols; x++) {
                int v = Integer.parseInt(line.substring(x * 2, x * 2 + 2), 36);
                h[z][x] = v;
                min = Math.min(min, v);
                max = Math.max(max, v);
            }
        }
        int range = Math.max(1, max - min);
        BufferedImage img = new BufferedImage(cols * SCALE, rows * SCALE, BufferedImage.TYPE_INT_RGB);
        for (int z = 0; z < rows; z++) {
            for (int x = 0; x < cols; x++) {
                float t = (h[z][x] - min) / (float) range;
                int rgb = shade(t);
                for (int py = 0; py < SCALE; py++) {
                    for (int px = 0; px < SCALE; px++) {
                        boolean grid = px == 0 || py == 0;
                        img.setRGB(x * SCALE + px, z * SCALE + py, grid ? darker(rgb) : rgb);
                    }
                }
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }

    private static int shade(float t) {
        // low = deep blue, mid = green, high = sand/white
        int r, g, b;
        if (t < 0.5f) {
            float u = t * 2f;
            r = (int) (30 * (1 - u) + 70 * u);
            g = (int) (90 * (1 - u) + 160 * u);
            b = (int) (200 * (1 - u) + 90 * u);
        } else {
            float u = (t - 0.5f) * 2f;
            r = (int) (70 * (1 - u) + 225 * u);
            g = (int) (160 * (1 - u) + 215 * u);
            b = (int) (90 * (1 - u) + 200 * u);
        }
        return (r << 16) | (g << 8) | b;
    }

    private static int darker(int rgb) {
        int r = ((rgb >> 16) & 0xff) * 3 / 4;
        int g = ((rgb >> 8) & 0xff) * 3 / 4;
        int b = (rgb & 0xff) * 3 / 4;
        return (r << 16) | (g << 8) | b;
    }
}
