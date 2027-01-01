package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Map;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.Assert.assertThrows;

/**
 * Tests how {@link DedupChunkStore} and {@link DedupContainer} treat records that are damaged or not supported.
 */
public class DedupChunkStoreTest {

    private static final int OFFSET = 0x5000;
    private static final byte[] DATA = {1, 2, 3, 4};

    private final ByteBuffer container = DedupTestData.buffer(OFFSET + 0x200);

    @Test
    public void testReadsAChunkAndKeepsIt() throws Exception {
        putChunk(0, DATA.length);
        DedupChunkStore store = store("Data");
        DedupStreamMap map = map(OFFSET, DATA.length);

        DedupChunkStore.Chunk chunk = store.getChunk(map, 0);

        assertThat(chunk.getData(), is(DATA));
        assertThat(chunk.isDamaged(), is(false));
        assertThat(store.getChunk(map, 0), is(sameInstance(chunk)));
    }

    @Test
    public void testFindsAChunkInTheHotspotDirectory() throws Exception {
        putChunk(0, DATA.length);
        assertThat(store("Hotspot").getChunk(map(OFFSET, DATA.length), 0).getData(), is(DATA));
    }

    @Test
    public void testPrefersTheDirectoryWhoseChunkMatchesItsHash() throws Exception {
        ByteBuffer other = DedupTestData.buffer(OFFSET + 0x200);
        DedupTestData.putRecord(other, OFFSET, 7, DedupRecord.TYPE_CHUNK, 0, DATA.length, new byte[] {9, 9, 9, 9});
        putChunk(0, DATA.length);
        DedupChunkStore store = new DedupChunkStore(name -> new DedupContainers(name, new DedupTestData.TestDirectory(
            name.equals("Data") ? other.array() : container.array(), Collections.singleton("00000001.00000001.ccc"))));

        DedupChunkStore.Chunk chunk = store.getChunk(map(OFFSET, DATA.length), 0);

        assertThat(chunk.getData(), is(DATA));
        assertThat(chunk.isDamaged(), is(false));
    }

    @Test
    public void testUsesTheOtherDirectoryIfTheChunkCannotBeRead() throws Exception {
        ByteBuffer other = DedupTestData.buffer(OFFSET + 0x200);
        DedupTestData.putRecord(other, OFFSET, 7, DedupRecord.TYPE_CHUNK, 9, DATA.length, DATA);
        putChunk(0, DATA.length);
        DedupChunkStore store = new DedupChunkStore(name -> new DedupContainers(name, new DedupTestData.TestDirectory(
            name.equals("Data") ? other.array() : container.array(), Collections.singleton("00000001.00000001.ccc"))));

        assertThat(store.getChunk(map(OFFSET, DATA.length), 0).getData(), is(DATA));
    }

    @Test
    public void testInterruptionDoesNotGiveADamagedChunk() throws Exception {
        DedupTestData.putRecord(container, OFFSET, 7, DedupRecord.TYPE_CHUNK, 0, DATA.length, new byte[] {9, 9, 9, 9});
        DedupContainers.Directory data = new DedupContainers.Directory() {
            @Override
            public void list(Map<String, Long> files) throws IOException {
                throw new InterruptedIOException("interrupted");
            }

            @Override
            public DedupFileSource open(long reference) {
                throw new AssertionError();
            }
        };
        DedupContainers.Directory hotspot =
            new DedupTestData.TestDirectory(container.array(), Collections.singleton("00000001.00000001.ccc"));
        DedupChunkStore store = new DedupChunkStore(name -> new DedupContainers(name, name.equals("Data") ? data : hotspot));

        assertThrows(InterruptedIOException.class, () -> store.getChunk(map(OFFSET, DATA.length), 0));
    }

    @Test
    public void testAWrongHashInOneMapDoesNotAffectAnother() throws Exception {
        putChunk(0, DATA.length);
        DedupChunkStore store = store("Data");
        DedupStreamMap wrong = new DedupStreamMap(DedupTestData.streamMap(
            DedupTestData.mapEntry(DedupTestData.location(7, 1, OFFSET, 1), DATA.length, new byte[] {5})), 0);

        assertThat(store.getChunk(wrong, 0).isDamaged(), is(true));
        assertThat(store.getChunk(map(OFFSET, DATA.length), 0).isDamaged(), is(false));
        assertThat(store.getChunk(wrong, 0).isDamaged(), is(true));
    }

    @Test
    public void testChunkSizeThatOverflowsFails() throws Exception {
        putChunk(2, DATA.length);
        for (long end : new long[] {0x7fffffffL, 0x80000000L}) {
            byte[] entry = DedupTestData.mapEntry(DedupTestData.location(7, 1, OFFSET, 1), end, DATA);
            DedupStreamMap map = new DedupStreamMap(DedupTestData.streamMap(entry), Long.MIN_VALUE);
            IOException e = assertThrows(IOException.class, () -> store("Data").getChunk(map, 0));
            assertThat(e.getMessage(), containsString("invalid size"));
        }
    }

    @Test
    public void testUnsupportedCompressionFails() {
        for (int compression : new int[] {1, 3}) {
            putChunk(compression, DATA.length);
            assertFails(OFFSET, DATA.length, "unsupported compression format " + compression);
        }
    }

    @Test
    public void testDamagedCompressedChunkFails() {
        putChunk(2, DATA.length);
        assertFails(OFFSET, DATA.length, "cannot be decompressed");
    }

    @Test
    public void testInvalidSizesFail() {
        putChunk(0, DATA.length);
        assertFails(OFFSET, DATA.length + 1, "holds 4 bytes, not 5");
        assertFails(OFFSET, DedupChunkStore.MAX_CHUNK_SIZE + 1, "invalid size");
        putChunk(0, 0x1000);
        assertFails(OFFSET, 0x1000, "invalid size");
        putChunk(0, -1);
        assertFails(OFFSET, DATA.length, "invalid size");
    }

    @Test
    public void testMissingRecordFails() {
        putChunk(0, DATA.length);
        assertFails(OFFSET + 0x100, DATA.length, "is not in Data");
        assertFails(-1, DATA.length, "is not in Data");
    }

    @Test
    public void testRecordOfAnotherTypeFails() {
        DedupTestData.putRecord(container, OFFSET, 7, DedupRecord.TYPE_STREAM_MAP, 0, DATA.length, DATA);
        assertFails(OFFSET, DATA.length, "is not in Data");
    }

    @Test
    public void testMissingContainerFails() {
        IOException e = assertThrows(IOException.class, () -> store("Other").getChunk(map(OFFSET, DATA.length), 0));
        assertThat(e.getMessage(), containsString("is missing"));
    }

    @Test
    public void testStreamMapOfAnotherRangeFailsAlsoIfItIsKnown() throws Exception {
        byte[] map = DedupTestData.streamMap(DedupTestData.mapEntry(DedupTestData.location(7, 1, OFFSET, 1), 4, DATA));
        DedupTestData.putRecord(container, OFFSET, 8, DedupRecord.TYPE_STREAM_MAP, 0, map.length, map);
        DedupChunkStore store = store("Stream");
        byte[] location = DedupTestData.location(8, 1, OFFSET, 1);

        assertThat(store.getStreamMap(DedupRange.readShort(location, 0, 4)).getEnd(0), is(4L));
        IOException e = assertThrows(IOException.class, () -> store.getStreamMap(DedupRange.readShort(location, 0, 5)));
        assertThat(e.getMessage(), containsString("is not that of range 0-5"));
    }

    private void putChunk(int compression, int size) {
        DedupTestData.putRecord(container, OFFSET, 7, DedupRecord.TYPE_CHUNK, compression, size, DATA);
    }

    private DedupChunkStore store(String onlyDirectory) {
        return new DedupChunkStore(name -> new DedupContainers(name, new DedupTestData.TestDirectory(container.array(),
            name.equals(onlyDirectory) ? Collections.singleton("00000001.00000001.ccc") : Collections.emptySet())));
    }

    private static DedupStreamMap map(int offset, long size) throws Exception {
        byte[] entry = DedupTestData.mapEntry(DedupTestData.location(7, 1, offset, 1), size, DATA);
        return new DedupStreamMap(DedupTestData.streamMap(entry), 0);
    }

    private void assertFails(int offset, long size, String message) {
        IOException e = assertThrows(IOException.class, () -> store("Data").getChunk(map(offset, size), 0));
        assertThat(e.getMessage(), containsString(message));
    }
}
