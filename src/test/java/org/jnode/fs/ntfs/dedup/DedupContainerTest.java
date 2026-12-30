package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * Tests how {@link DedupContainer} follows the redirection table.
 */
public class DedupContainerTest {

    private static final int OLD_OFFSET = 0x5100;
    private static final int NEW_OFFSET = 0x5000;
    private static final byte[] DATA = {1, 2, 3, 4};

    private final ByteBuffer data = DedupTestData.buffer(0x6000);

    @Test
    public void testFollowsEitherCopyOfTheTable() throws Exception {
        for (int table : new int[] {0x3000, 0x4000}) {
            data.clear();
            data.put(new byte[0x5000]);
            putTable(table, 1);
            DedupTestData.putRecord(data, NEW_OFFSET, 7, DedupRecord.TYPE_CHUNK, 0, DATA.length, DATA);

            assertThat(read(), is(DATA));
        }
    }

    @Test
    public void testTheFirstTableCountsIfTheyDiffer() throws Exception {
        putTable(0x4000, 1);
        data.putInt(0x4024, 0x5080);
        putTable(0x3000, 1);
        DedupTestData.putRecord(data, 0x5080, 7, DedupRecord.TYPE_CHUNK, 0, 1, new byte[] {9});
        DedupTestData.putRecord(data, NEW_OFFSET, 7, DedupRecord.TYPE_CHUNK, 0, DATA.length, DATA);

        assertThat(read(), is(DATA));
    }

    @Test
    public void testUsesTheSecondTableIfTheFirstCannotBeRead() throws Exception {
        putTable(0x4000, 1);
        DedupTestData.putRecord(data, NEW_OFFSET, 7, DedupRecord.TYPE_CHUNK, 0, DATA.length, DATA);
        DedupFileSource whole = DedupTestData.source(data.array());

        assertThat(read(new DedupFileSource() {
            @Override
            public long getLength() {
                return whole.getLength();
            }

            @Override
            public void read(long offset, byte[] dest, int destOffset, int length) throws IOException {
                if (offset == 0x3000) {
                    throw new IOException("bad sector");
                }
                whole.read(offset, dest, destOffset, length);
            }
        }), is(DATA));
    }

    @Test
    public void testInterruptedTableIsReadAgain() throws Exception {
        putTable(0x3000, 1);
        // The backup names another record only, so on its own it is not enough
        putTable(0x4000, 1);
        data.putInt(0x4020, 8);
        DedupTestData.putRecord(data, NEW_OFFSET, 7, DedupRecord.TYPE_CHUNK, 0, DATA.length, DATA);
        DedupFileSource whole = DedupTestData.source(data.array());
        boolean[] interrupted = {false};
        DedupContainer container = new DedupContainer("test", new DedupFileSource() {
            @Override
            public long getLength() {
                return whole.getLength();
            }

            @Override
            public void read(long offset, byte[] dest, int destOffset, int length) throws IOException {
                if (offset == 0x3000 && !interrupted[0]) {
                    interrupted[0] = true;
                    throw new InterruptedIOException("interrupted");
                }
                whole.read(offset, dest, destOffset, length);
            }
        });

        assertThrows(InterruptedIOException.class, () -> read(container));
        assertThat(read(container), is(DATA));
    }

    @Test
    public void testSaysWhyNeitherTableCanBeRead() {
        DedupFileSource whole = DedupTestData.source(data.array());
        IOException e = assertThrows(IOException.class, () -> read(new DedupFileSource() {
            @Override
            public long getLength() {
                return whole.getLength();
            }

            @Override
            public void read(long offset, byte[] dest, int destOffset, int length) throws IOException {
                if (offset == 0x3000 || offset == 0x4000) {
                    throw new IOException("bad sector");
                }
                whole.read(offset, dest, destOffset, length);
            }
        }));
        assertThat(e.getMessage(), containsString("bad sector"));
    }

    @Test
    public void testSaysWhenTheTableHasMoreThanCanBeRead() {
        putTable(0x3000, 509);
        IOException e = assertThrows(IOException.class, this::read);
        assertThat(e.getMessage(), containsString("more moved records than the 508"));
    }

    private void putTable(int offset, int count) {
        data.position(offset);
        data.put("Rrtl".getBytes(StandardCharsets.US_ASCII)).putInt(1).putInt(count).putInt(8).position(offset + 0x20);
        data.putInt(7).putInt(NEW_OFFSET);
    }

    private byte[] read() throws IOException {
        return read(DedupTestData.source(data.array()));
    }

    private static byte[] read(DedupFileSource source) throws IOException {
        return read(new DedupContainer("test", source));
    }

    private static byte[] read(DedupContainer container) throws IOException {
        DedupRecordLocation location = DedupRecordLocation.read(DedupTestData.location(7, 1, OLD_OFFSET, 1), 0);
        return container.read(location, DedupRecord.TYPE_CHUNK, 100, (record, payload) -> payload);
    }
}
