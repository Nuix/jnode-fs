package org.jnode.fs.ntfs;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Iterator;
import org.jnode.fs.FSEntry;
import org.jnode.fs.ntfs.index.NTFSIndex;
import org.jnode.util.LittleEndian;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.Assert.assertThrows;

/**
 * Tests damage to the chunk store, and to what is around a deduplicated file.
 */
public class NTFSDedupDamagedVolumeTest extends NTFSDedupDamagedImageTestCase {

    @Test
    public void testFlagsOutsideTheRecordDoNotMatter() throws Exception {
        // Where the value is in the attribute
        image[findAttribute(getRecord("readable/plain.txt"), STANDARD_INFORMATION) + 0x15] = 4;

        assertReads("readable/plain.txt", 0, "plain line 000000");
    }

    @Test
    public void testDamagedDataRunsDoNotGiveTheOldContent() throws Exception {
        int attribute = findAttribute(getRecord("readable/recalled-no-bitmap.txt"), DATA);
        int run = attribute + LittleEndian.getUInt16(image, attribute + 0x20);
        // The end of the runs, in place of the second one
        image[run + 1 + (image[run] & 0xf) + (image[run] >> 4)] = 0;

        assertReads("readable/recalled-no-bitmap.txt", 0, "recalled line 000000");
        assertFails("readable/recalled-no-bitmap.txt", 65536, "its data runs are damaged");
    }

    @Test
    public void testLostDataRunsDoNotGiveTheOldContent() throws Exception {
        int offset = getRecord("readable/recalled-no-bitmap.txt");
        int attribute = findAttribute(offset, DATA);
        int run = attribute + LittleEndian.getUInt16(image, attribute + 0x20);
        image[run + 1 + (image[run] & 0xf) + (image[run] >> 4)] = 0;
        FileRecord record = new FileRecord(open().getNTFSVolume(), (offset - MFT_OFFSET) / RECORD_SIZE,
            Arrays.copyOfRange(image, offset, offset + RECORD_SIZE), 0) {
            @Override
            public boolean isAttributeListIncomplete() {
                return true;
            }
        };

        // The runs that are left could be those of any part of the file
        IOException e = assertThrows(IOException.class, () -> record.readData(0, new byte[10], 0, 10));
        assertThat(e.getMessage(), containsString("its data runs are damaged"));
    }

    @Test
    public void testDataRunLongerThanTheFileDoesNotGiveTheOldContent() throws Exception {
        int attribute = findAttribute(getRecord("readable/recalled-no-bitmap.txt"), DATA);
        // The length of the first run, which moves the second one
        image[attribute + LittleEndian.getUInt16(image, attribute + 0x20) + 1] = (byte) 0xff;

        assertFails("readable/recalled-no-bitmap.txt", 65536, "its data runs are damaged");
    }

    @Test
    public void testDamagedReparsePointDoesNotMatterWithoutAChunkStore() throws Exception {
        int value = findAttributeValue(getRecord("readable/short-format.txt"), REPARSE_POINT);
        Arrays.fill(image, value, value + 16, (byte) 0);
        int index = findAttributeValue(getRecord("System Volume Information/Dedup"), INDEX_ROOT);
        // The first letter of the name in the only entry
        assertThat(image[index + 0x20 + 0x10 + 0x42], is((byte) 'C'));
        image[index + 0x20 + 0x10 + 0x42] = 'X';

        assertReads("readable/short-format.txt", 0, "\0\0\0\0");
    }

    @Test
    public void testMissingStoreStillReadsWhatTheFileHolds() throws Exception {
        int value = findAttributeValue(getRecord("readable/recalled.txt"), REPARSE_POINT);
        int storeId = indexOf(new byte[] {0x70, 0x1a, 0x3c, 0x5d}, value);
        image[storeId] = 0;

        assertFails("readable/recalled.txt", 0, "is missing");
        assertReads("readable/recalled.txt", 81920, "written since ***");
        assertFails("readable/recalled.txt", 86016, "is missing");
    }

    @Test
    public void testDamagedStoreDirectoryFails() throws Exception {
        int dedup = getRecord("System Volume Information/Dedup");
        int index = findAttributeValue(dedup, INDEX_ROOT);
        // The length of the first index entry
        Arrays.fill(image, index + 0x28, index + 0x2a, (byte) 0);

        assertFails("readable/short-format.txt", 0, "cannot be read");
        assertReads("readable/recalled.txt", 81920, "written since ***");
        assertReads("readable/plain.txt", 0, "plain line 000000");

        // There may be a chunk store, so a file that may be deduplicated must not read as zeros
        int value = findAttributeValue(getRecord("readable/short-format.txt"), REPARSE_POINT);
        Arrays.fill(image, value, value + 16, (byte) 0);
        assertFails("readable/short-format.txt", 0, "holds other data");
    }

    @Test(timeout = 60_000)
    public void testReparsePointOnTheMftIsIgnored() throws Exception {
        int source = findAttribute(getRecord("readable/short-format.txt"), REPARSE_POINT);
        int length = LittleEndian.getInt32(image, source + 4);
        int end = findAttribute(MFT_OFFSET, END);
        System.arraycopy(image, source, image, end, length);
        ByteBuffer.wrap(image).putInt(end + length, END);
        LittleEndian.setInt32(image, MFT_OFFSET + 0x18, end + length + 8 - MFT_OFFSET);
        // The last two bytes of a sector are kept in the header, after the number that takes their place
        int fixUps = MFT_OFFSET + LittleEndian.getUInt16(image, MFT_OFFSET + 4);
        System.arraycopy(image, MFT_OFFSET + 510, image, fixUps + 2, 2);
        System.arraycopy(image, fixUps, image, MFT_OFFSET + 510, 2);

        assertThat(open().getNTFSVolume().getMFT().getDedupStream(), is(nullValue()));
        assertReads("readable/plain.txt", 0, "plain line 000000");
        assertReads("readable/short-format.txt", 0, "short-format line");
    }

    @Test(timeout = 60_000)
    public void testIndexBlockThatRefersToItselfEnds() throws Exception {
        int block = findRootIndexBlock();
        int entry = block + 0x18 + LittleEndian.getInt32(image, block + 0x18);
        while ((image[entry + 0xc] & 2) == 0) {
            entry += LittleEndian.getUInt16(image, entry + 8);
        }
        LittleEndian.setInt16(image, entry + 8, 0x18);
        image[entry + 0xc] = 3;
        LittleEndian.setInt64(image, entry + 0x10, LittleEndian.getInt64(image, block + 0x10));
        LittleEndian.setInt32(image, block + 0x1c, LittleEndian.getInt32(image, block + 0x1c) + 8);

        assertThat(new NTFSIndex(((NTFSEntry) open().getRootEntry()).getFileRecord(), "$I30").search(unused -> 1), is(nullValue()));
        int count = 0;
        for (Iterator<? extends FSEntry> entries = open().getRootEntry().getDirectory().iterator(); entries.hasNext(); entries.next()) {
            count++;
        }
        assertThat(count, is(greaterThan(5)));
        assertReads("readable/short-format.txt", 0, "short-format line");
    }
}
