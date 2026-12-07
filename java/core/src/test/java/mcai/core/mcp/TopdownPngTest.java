package mcai.core.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class TopdownPngTest {
    @Test
    void rendersValidPng() throws Exception {
        List<String> lines = new ArrayList<>();
        for (int z = 0; z < 16; z++) {
            StringBuilder sb = new StringBuilder();
            for (int x = 0; x < 16; x++) sb.append(String.format("%2s", Integer.toString(70 + (x + z) % 5, 36)).replace(' ', '0'));
            lines.add(sb.toString());
        }
        String b64 = TopdownPng.renderBase64(lines);
        byte[] png = Base64.getDecoder().decode(b64);
        assertEquals((byte) 0x89, png[0]);
        assertEquals('P', png[1]);
        assertEquals('N', png[2]);
        assertEquals('G', png[3]);
        int width = ((png[16] & 0xff) << 24) | ((png[17] & 0xff) << 16) | ((png[18] & 0xff) << 8) | (png[19] & 0xff);
        assertEquals(16 * 8, width);
        int height = ((png[20] & 0xff) << 24) | ((png[21] & 0xff) << 16) | ((png[22] & 0xff) << 8) | (png[23] & 0xff);
        assertEquals(16 * 8, height);
    }
}
