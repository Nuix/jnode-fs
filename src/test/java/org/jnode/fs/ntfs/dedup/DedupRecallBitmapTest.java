package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.util.zip.CRC32;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * Tests {@link DedupRecallBitmap}.
 */
public class DedupRecallBitmapTest {

    private static final byte[] NONE = {};

    @Test
    public void testBlocks() throws Exception {
        DedupRecallBitmap bitmap = open(1, 12, 0, 0, bits(0x04, 0x80));

        assertThat(bitmap.isRecalled(0x1fff), is(false));
        assertThat(bitmap.isRecalled(0x2000), is(true));
        assertThat(bitmap.isRecalled(0x2fff), is(true));
        assertThat(bitmap.isRecalled(0x3000), is(false));
        assertThat(bitmap.isRecalled(0xf000), is(true));
        assertThat(bitmap.isRecalled(0x10000), is(false));
        assertThat(bitmap.isRecalled(Long.MAX_VALUE), is(false));
        assertThat(bitmap.getBlockEnd(0x2001), is(0x3000L));
    }

    @Test
    public void testNothingRecalled() throws Exception {
        assertThat(open(1, 12, 0, 0, NONE).isRecalled(0), is(false));
    }

    @Test
    public void testUnsupportedKindsFail() {
        assertUnsupported(2, 12, 0, 0);
        assertUnsupported(1, 0, 0, 0);
        assertUnsupported(1, 8, 0, 0);
        assertUnsupported(1, 21, 0, 0);
        assertUnsupported(1, 12, 1, 0);
        assertUnsupported(1, 12, 0, 1);
    }

    @Test
    public void testDamagedBitmapFails() {
        byte[] bits = bits(1, 2);
        bits[0] = 3;
        IOException e = assertThrows(IOException.class, () -> open(1, 12, 0, 0, bits));
        assertThat(e.getMessage(), containsString("checksum"));
    }

    private static void assertUnsupported(int version, int shift, int depth, int oldLayout) {
        IOException e = assertThrows(IOException.class, () -> open(version, shift, depth, oldLayout, bits(1)));
        assertThat(e.getMessage(), containsString("unsupported"));
    }

    private static byte[] bits(int... values) {
        byte[] bits = new byte[values.length + 4];
        CRC32 crc = new CRC32();
        for (int i = 0; i < values.length; i++) {
            bits[i] = (byte) values[i];
            crc.update(values[i]);
        }
        System.arraycopy(DedupTestData.u32((int) crc.getValue()), 0, bits, values.length, 4);
        return bits;
    }

    private static DedupRecallBitmap open(int version, int shift, int depth, int oldLayout, byte[] bits) throws IOException {
        byte[] data = DedupTestData.block("RbRp", DedupTestData.u32(version), DedupTestData.u32(shift),
            DedupTestData.u32(depth), NONE, NONE, NONE, bits, DedupTestData.u32(oldLayout));
        return new DedupRecallBitmap(new DedupPropertyBlock(data, 0, data.length, "RbRp"), data);
    }
}
