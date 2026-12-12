package mcai.core.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class TopdownPngTest {
    private static List<String> map(int rows, int cols) {
        List<String> lines = new ArrayList<>();
        for (int z = 0; z < rows; z++) {
            StringBuilder sb = new StringBuilder();
            for (int x = 0; x < cols; x++) {
                sb.append(String.format("%2s", Integer.toString(70 + (x + z) % 5, 36)).replace(' ', '0'));
            }
            lines.add(sb.toString());
        }
        return lines;
    }

    private static int ihdrInt(byte[] png, int offset) {
        return ((png[offset] & 0xff) << 24) | ((png[offset + 1] & 0xff) << 16)
            | ((png[offset + 2] & 0xff) << 8) | (png[offset + 3] & 0xff);
    }

    @Test
    void rendersValidPng() throws Exception {
        String b64 = TopdownPng.renderBase64(map(16, 16));
        byte[] png = Base64.getDecoder().decode(b64);
        assertEquals((byte) 0x89, png[0]);
        assertEquals('P', png[1]);
        assertEquals('N', png[2]);
        assertEquals('G', png[3]);
        assertEquals(16 * 8, ihdrInt(png, 16));
        assertEquals(16 * 8, ihdrInt(png, 20));
    }

    @Test
    void defaultCapLeavesSmallRegionUnchanged() throws Exception {
        TopdownPng.Rendered r = TopdownPng.render(map(16, 16), TopdownPng.DEFAULT_MAX_SIZE);
        assertEquals(128, r.width());
        assertEquals(128, r.height());
        assertEquals(128, r.naturalWidth());
        assertEquals(128, r.naturalHeight());
        assertFalse(r.downsampled());
    }

    @Test
    void defaultCapDownsamplesOversizedRegion() throws Exception {
        TopdownPng.Rendered r = TopdownPng.render(map(80, 80), TopdownPng.DEFAULT_MAX_SIZE);
        assertEquals(640, r.naturalWidth());
        assertEquals(640, r.naturalHeight());
        assertEquals(512, r.width());
        assertEquals(512, r.height());
        assertTrue(r.downsampled());
        byte[] png = Base64.getDecoder().decode(r.base64());
        assertEquals(512, ihdrInt(png, 16));
        assertEquals(512, ihdrInt(png, 20));
    }

    @Test
    void downsamplePreservesAspectRatioOnLongestSide() throws Exception {
        TopdownPng.Rendered wide = TopdownPng.render(map(10, 20), 100);
        assertEquals(160, wide.naturalWidth());
        assertEquals(80, wide.naturalHeight());
        assertEquals(100, wide.width());
        assertEquals(50, wide.height());
        assertTrue(wide.downsampled());

        TopdownPng.Rendered tall = TopdownPng.render(map(20, 10), 100);
        assertEquals(80, tall.naturalWidth());
        assertEquals(160, tall.naturalHeight());
        assertEquals(50, tall.width());
        assertEquals(100, tall.height());
    }

    @Test
    void nonPositiveMaxSizeDisablesCap() throws Exception {
        TopdownPng.Rendered r = TopdownPng.render(map(80, 80), 0);
        assertEquals(640, r.width());
        assertEquals(640, r.height());
        assertFalse(r.downsampled());
    }
}
