package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * Tests how {@link DedupStream} takes a file apart when nothing but its allocated clusters says what was written. The
 * chunk store is missing, so only what comes from the file itself can be read.
 */
public class DedupStreamTest {

    private static final int CLUSTER = 1024;

    @Test
    public void testBlockIsTakenOnlyAsFarAsItIsAllocated() throws Exception {
        byte[] file = new byte[8 * CLUSTER];
        Arrays.fill(file, 5 * CLUSTER, 6 * CLUSTER, (byte) 7);
        DedupStream stream = stream(file, 5 * CLUSTER, 6 * CLUSTER);

        byte[] read = new byte[CLUSTER];
        stream.read(5 * CLUSTER, read, 0, CLUSTER);

        assertThat(read, is(Arrays.copyOfRange(file, 5 * CLUSTER, 6 * CLUSTER)));
        for (int cluster : new int[] {0, 4, 6, 7}) {
            assertFails("missing", () -> stream.read(cluster * CLUSTER, new byte[1], 0, 1));
        }
        assertThrows(IOException.class, () -> stream.read(5 * CLUSTER, new byte[CLUSTER + 1], 0, CLUSTER + 1));
    }

    @Test(timeout = 10_000)
    public void testReadOutsideTheFileFails() {
        byte[] file = new byte[5000];
        Arrays.fill(file, (byte) 1);
        DedupStream stream = stream(file, 0, 8192);
        assertFails("are not in the file", () -> stream.read(5000, new byte[1], 0, 1));
        assertFails("are not in the file", () -> stream.read(4999, new byte[2], 0, 2));
        assertFails("are not in the file", () -> stream.read(-1, new byte[1], 0, 1));
    }

    @Test
    public void testZerosInABlockThatHoldsDataAreRead() throws Exception {
        byte[] file = new byte[3 * 4096];
        file[4096] = 1;
        file[2 * 4096] = 1;
        DedupStream stream = stream(file, 4096, 3 * 4096);

        byte[] read = new byte[5000];
        stream.read(4096 + 1000, read, 0, read.length);

        assertThat(read, is(Arrays.copyOfRange(file, 4096 + 1000, 4096 + 6000)));
    }

    @Test
    public void testReadStopsAtAHoleAfterADamagedLength() throws Exception {
        byte[] file = new byte[4 * CLUSTER];
        Arrays.fill(file, CLUSTER, 2 * CLUSTER, (byte) 7);
        DedupStream stream = stream(file, CLUSTER, 2 * CLUSTER, reparseData(CLUSTER));

        byte[] read = new byte[CLUSTER];
        stream.read(CLUSTER, read, 0, CLUSTER);

        assertThat(read, is(Arrays.copyOfRange(file, CLUSTER, 2 * CLUSTER)));
        assertFails("cannot tell whether the file was deduplicated", () -> stream.read(CLUSTER, new byte[2 * CLUSTER], 0, 2 * CLUSTER));
    }

    @Test
    public void testBlockWithDataInItsNextClusterIsRead() throws Exception {
        byte[] file = new byte[4096];
        file[3000] = 1;
        DedupStream stream = stream(file, 1024, 2048);
        stream.read(1024, new byte[1024], 0, 1024);
    }

    @Test
    public void testZerosBeforeAppendedDataInTheSameBlockFail() throws Exception {
        byte[] file = new byte[4096];
        file[2000] = 1;
        DedupStream stream = stream(file, 0, 4096, reparseData(1000));
        // The appended data says nothing about the zeros before it, which are looked up in the chunk store
        assertFails("missing", () -> stream.read(0, new byte[1000], 0, 1000));
    }

    @Test
    public void testAllocatedZerosFail() {
        DedupStream stream = stream(new byte[4096], 0, 4096);
        assertThrows(IOException.class, () -> stream.read(0, new byte[1], 0, 1));
    }

    @Test(timeout = 10_000)
    public void testDamagedRangesAreJoined() {
        DedupStream stream = stream(new byte[0], 0, 0);
        int count = 1_000_000;
        for (int i = 0; i < count; i += 2) {
            stream.addDamagedRange(i * 10L, i * 10L + 10);
        }
        assertThat(stream.getDamagedRanges().size(), is(count / 2));

        for (int i = count - 1; i > 0; i -= 2) {
            stream.addDamagedRange(i * 10L, i * 10L + 10);
        }
        stream.addDamagedRange(50, 60);
        stream.addDamagedRange(count * 10L - 5, count * 10L);
        assertThat(stream.getDamagedRanges(), is(Collections.singletonMap(0L, count * 10L)));
    }

    private static void assertFails(String message, ThrowingRunnable read) {
        IOException e = assertThrows(IOException.class, read);
        assertThat(e.getMessage(), containsString(message));
    }

    /**
     * Makes reparse data of the short format, with a checksum that is wrong.
     */
    private static DedupReparseData reparseData(long optimisedLength) throws IOException {
        byte[] data = DedupTestData.buffer(0x100).putShort((short) 0x0201).putShort((short) 0).putInt(0).putLong(optimisedLength).array();
        return new DedupReparseData(data, "test");
    }

    private static DedupStream stream(byte[] file, long start, long end) {
        return stream(file, start, end, null);
    }

    private static DedupStream stream(byte[] file, long start, long end, DedupReparseData reparseData) {
        return new DedupStream(DedupTestData.source(file), new DedupStream.Allocation() {
            @Override
            public boolean isAllocated(long offset) {
                return offset >= start && offset < end;
            }

            @Override
            public boolean isKnown(long offset) {
                return true;
            }

            @Override
            public long getEnd(long offset) {
                return offset < start ? start : offset < end ? end : Long.MAX_VALUE;
            }
        }, reparseData, null, new IOException("missing"));
    }
}
