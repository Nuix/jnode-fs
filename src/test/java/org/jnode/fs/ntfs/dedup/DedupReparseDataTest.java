package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * Tests {@link DedupReparseData} with short and damaged data. The image tests cover the whole ones.
 */
public class DedupReparseDataTest {

    @Test
    public void testShortFormat() throws Exception {
        DedupReparseData data = new DedupReparseData(shortFormat(), "test");

        assertThat(data.getStoreId(), is("{03020100-0504-0706-0809-0A0B0C0D0E0F}"));
        assertThat(data.getRanges(), hasSize(1));
        assertThat(data.getRanges().get(0).getEnd(), is(1000L));
        assertThat(data.getRanges().get(0).getStreamMap().getRecordId(), is(5L));
        assertThat(data.getOptimisedLength(), is(1000L));
    }

    @Test
    public void testDataThatIsTooShortFails() {
        for (int length : new int[] {0, 3, 4, 0x47}) {
            IOException e = assertThrows(IOException.class,
                () -> new DedupReparseData(Arrays.copyOf(shortFormat(), length), "test"));
            assertThat(e.getMessage(), containsString("holds only " + length + " bytes"));
        }
    }

    @Test
    public void testInvalidFileSizeFails() {
        byte[] data = shortFormat();
        Arrays.fill(data, 8, 16, (byte) 0);
        assertThrows(IOException.class, () -> new DedupReparseData(data, "test"));
    }

    @Test
    public void testSeveralRangesInOnePropertyWithoutTheDamagedOnes() throws Exception {
        byte[] none = {};
        byte[] ranges = DedupTestData.buffer(4 * 0x40).put(range(1, 0, 100)).put(range(2, Long.MIN_VALUE, 100))
            .put(range(3, 200, 200)).put(range(4, 100, 300)).array();
        byte[] list = DedupTestData.block("DdRp", none, none, ranges, none, new byte[8], range(5, 300, 400));
        byte[] file = DedupTestData.block("FeRp", none, none, new byte[16], none, DedupTestData.buffer(8).putLong(150).array(),
            none, DedupTestData.u32(2), none, list);
        byte[] data = DedupTestData.buffer(4 + file.length).putShort((short) 0x0103).putShort((short) 0).put(file).array();

        List<Long> ids = new ArrayList<>();
        DedupReparseData reparseData = new DedupReparseData(data, "test");
        for (DedupRange range : reparseData.getRanges()) {
            ids.add(range.getStreamMap().getRecordId());
        }

        assertThat(ids, is(Arrays.asList(1L, 4L, 5L)));
        // Not the 150 bytes it gives, as there are ranges after them
        assertThat(reparseData.getOptimisedLength(), is(400L));
    }

    @Test
    public void testPropertiesThatShareTheirBytesDoNotMultiplyTheRanges() throws Exception {
        byte[][] values = new byte[1000][];
        Arrays.fill(values, new byte[0]);
        values[999] = range(1, 0, 100);
        byte[] list = DedupTestData.block("DdRp", values);
        for (int i = 2; i < 999; i++) {
            System.arraycopy(list, 0x10 + 999 * 8, list, 0x10 + i * 8, 8);
        }
        byte[] none = {};
        byte[] file = DedupTestData.block("FeRp", none, none, new byte[16], none, new byte[8], none, DedupTestData.u32(2), none, list);
        byte[] data = DedupTestData.buffer(4 + file.length).putInt(0x0103).put(file).array();

        assertThat(new DedupReparseData(data, "test").getRanges().size(), is(data.length / 0x40));
    }

    private static byte[] range(int recordId, long start, long end) {
        return DedupTestData.buffer(0x40).put(DedupTestData.location(recordId, 1, 0x5000, 1)).put(new byte[0x20]).putLong(end)
            .putLong(start).array();
    }

    @Test
    public void testDamagedPropertyBlockFails() {
        // Missing, larger than the data, and with more properties than fit
        assertFails("0301 0000", "is missing");
        assertFails("0301 0000 46655270 00000000 00010000 0000 0000", "is damaged");
        assertFails("0301 0000 46655270 00000000 10000000 0000 ffff", "is damaged");
        // No chunk store property
        assertFails("0301 0000 46655270 00000000 10000000 0000 0000", "property 2 of the FeRp block");
        // A chunk store property that is outside the block
        assertFails("0301 0000 46655270 00000000 28000000 0000 0300 0000000000000000 0000000000000000 0c00100020000000",
            "property 2 of the FeRp block");
    }

    private static void assertFails(String hex, String message) {
        IOException e = assertThrows(IOException.class, () -> new DedupReparseData(DedupTestData.bytes(hex), "test"));
        assertThat(e.getMessage(), containsString(message));
    }

    private static byte[] shortFormat() {
        return DedupTestData.buffer(0x7c).putShort((short) 0x0201).putShort((short) 0x7c).putInt(0).putLong(1000).putLong(0)
            .put(DedupTestData.bytes("000102030405060708090a0b0c0d0e0f")).putLong(0).putLong(0)
            .put(DedupTestData.location(5, 0x10000, 0x5000, 1)).array();
    }
}
