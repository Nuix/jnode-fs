package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * Tests {@link DedupStreamMap}.
 */
public class DedupStreamMapTest {

    private static final byte[] CHUNK = {1, 2, 3};

    @Test
    public void testFindsTheChunkHoldingAnOffset() throws Exception {
        DedupStreamMap map = new DedupStreamMap(DedupTestData.streamMap(entry(1, 150), entry(2, 170), entry(3, 300)), 100);

        assertThat(map.find(99), is(-1));
        assertThat(map.find(100), is(0));
        assertThat(map.find(149), is(0));
        assertThat(map.find(150), is(1));
        assertThat(map.find(299), is(2));
        assertThat(map.find(300), is(-1));
        assertThat(map.getStart(0), is(100L));
        assertThat(map.getStart(2), is(170L));
        assertThat(map.getChunk(2).getRecordId(), is(3L));
    }

    @Test
    public void testEndsBeforeAnEndMarkerOrADamagedEntry() throws Exception {
        assertThat(new DedupStreamMap(DedupTestData.streamMap(entry(1, 50), entry(0, 90)), 0).find(50), is(-1));
        assertThat(new DedupStreamMap(DedupTestData.streamMap(entry(1, 50), entry(2, 40), entry(3, 90)), 0).find(60), is(-1));
        assertThat(new DedupStreamMap(DedupTestData.streamMap(entry(1, 50), entry(2, -1)), 0).find(49), is(0));
    }

    @Test(timeout = 60_000)
    public void testLargeMap() throws Exception {
        int count = 200_000;
        ByteBuffer data = DedupTestData.buffer(8 + count * 0x40).put(DedupTestData.streamMap());
        for (int i = 1; i <= count; i++) {
            data.put(DedupTestData.location(i, 1, 0x5000, 1)).putLong(i * 10L).position(8 + i * 0x40);
        }

        DedupStreamMap map = new DedupStreamMap(data.array(), 0);

        for (int i = 0; i < count; i++) {
            assertThat(map.find(i * 10L + 5), is(i));
        }
    }

    @Test
    public void testTellsMapsOfOtherRangesApart() throws Exception {
        DedupStreamMap map = new DedupStreamMap(DedupTestData.streamMap(entry(1, 50), entry(2, 90)), 0);
        assertThat(map.isForRangeTo(90), is(true));
        assertThat(map.isForRangeTo(100), is(false));
        // The last entry is damaged, so the ones before it are still of use
        assertThat(new DedupStreamMap(DedupTestData.streamMap(entry(1, 50), entry(2, 40)), 0).isForRangeTo(90), is(true));
    }

    @Test
    public void testFailsWithoutASignature() {
        assertThrows(IOException.class, () -> new DedupStreamMap(new byte[100], 0));
        assertThrows(IOException.class, () -> new DedupStreamMap(new byte[] {'S', 'm', 'a', 'p'}, 0));
    }

    private static byte[] entry(int id, long end) throws Exception {
        return DedupTestData.mapEntry(DedupTestData.location(id, 1, 0x5000, 1), end, CHUNK);
    }
}
