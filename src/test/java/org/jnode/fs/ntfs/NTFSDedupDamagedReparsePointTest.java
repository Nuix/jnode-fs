package org.jnode.fs.ntfs;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import org.jnode.fs.ntfs.dedup.DedupStream;
import org.jnode.util.LittleEndian;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/**
 * Tests files whose reparse point is damaged or lost.
 */
public class NTFSDedupDamagedReparsePointTest extends NTFSDedupDamagedImageTestCase {

    @Test
    public void testDamagedTagDoesNotMatterIfTheDataIsIntact() throws Exception {
        for (String name : new String[] {"short-format.txt", "older-format.txt"}) {
            int value = findAttributeValue(getRecord("readable/" + name), REPARSE_POINT);
            for (int tag : new int[] {0, 0x80000012, 0x13}) {
                LittleEndian.setInt32(image, value, tag);
                assertReads("readable/" + name, 0, name.substring(0, 6));
            }
        }
    }

    @Test
    public void testReparsePointWithoutATagFails() throws Exception {
        int value = findAttributeValue(getRecord("readable/short-format.txt"), REPARSE_POINT);
        Arrays.fill(image, value, value + 16, (byte) 0);

        assertFails("readable/short-format.txt", 0, "holds other data");
        assertReads("readable/plain.txt", 0, "plain line 000000");

        // The flag can be damaged too, so the attribute is enough
        clearReparsePointFlag(getRecord("readable/short-format.txt"));
        assertFails("readable/short-format.txt", 0, "holds other data");
    }

    @Test
    public void testReparsePointOfAnotherFileFails() throws Exception {
        int source = findAttributeValue(getRecord("readable/moved-records.txt"), REPARSE_POINT);
        int value = findAttributeValue(getRecord("readable/older-format.txt"), REPARSE_POINT);
        int entry = indexOf("DdRp".getBytes(StandardCharsets.US_ASCII), value);
        int sourceEntry = indexOf("DdRp".getBytes(StandardCharsets.US_ASCII), source);
        // The location of the stream map, the first thing in the only range
        entry += LittleEndian.getInt32(image, entry + 0x10 + 2 * 8 + 4);
        sourceEntry += LittleEndian.getInt32(image, sourceEntry + 0x10 + 2 * 8 + 4);
        System.arraycopy(image, sourceEntry, image, entry, 16);

        assertFails("readable/older-format.txt", 0, "is not that of");
    }

    @Test
    public void testRecallBitmapIsNotTrustedIfTheReparsePointIsDamaged() throws Exception {
        int value = findAttributeValue(getRecord("readable/recalled.txt"), REPARSE_POINT);
        int bitmap = indexOf("RbRp".getBytes(StandardCharsets.US_ASCII), value);
        // The size of the bitmap, so nothing seems to have been written since
        LittleEndian.setInt16(image, bitmap + 0x10 + 6 * 8 + 2, 0);

        assertReads("readable/recalled.txt", 81920, "written since ***");
        DedupStream stream = ((NTFSFile) NTFSDedupTestFiles.getFile(open(), "readable/recalled.txt")).getFileRecord().getDedupStream();
        stream.read(0, new byte[10], 0, 10);
        assertThat(stream.getDamagedRanges(), is(Collections.singletonMap(0L, 200_000L)));
    }

    @Test
    public void testReparsePointOverwrittenWithOtherDataFails() throws Exception {
        int value = findAttributeValue(getRecord("readable/recalled.txt"), REPARSE_POINT);
        for (int sign : new int[] {0, 0x80}) {
            for (int i = 0; i < 1024; i++) {
                image[value + i] = (byte) (i * 7 + 1 | sign);
            }
            assertFails("readable/recalled.txt", 0, "holds other data");
            assertReads("readable/recalled.txt", 81920, "written since ***");
        }
    }

    @Test
    public void testDamagedFileSizeFails() throws Exception {
        int value = findAttributeValue(getRecord("readable/short-format.txt"), REPARSE_POINT);
        LittleEndian.setInt64(image, value + 16, 1000);

        assertFails("readable/short-format.txt", 0, "is not that of");
        assertFails("readable/short-format.txt", 100_000, "cannot tell");
    }

    @Test
    public void testDataAfterADamagedFileSizeIsReported() throws Exception {
        int value = findAttributeValue(getRecord("unreadable/recalled-short-format.txt"), REPARSE_POINT);
        LittleEndian.setInt32(image, value + 16, 1000);

        DedupStream stream =
            ((NTFSFile) NTFSDedupTestFiles.getFile(open(), "unreadable/recalled-short-format.txt")).getFileRecord().getDedupStream();
        stream.read(65536, new byte[100], 0, 100);
        stream.read(65600, new byte[100], 0, 100);

        assertThat(stream.getDamagedRanges(), is(Collections.singletonMap(65536L, 65700L)));
    }

    @Test
    public void testReparsePointThatCannotBeReadFails() throws Exception {
        int attribute = findAttribute(getRecord("readable/recalled.txt"), REPARSE_POINT);
        int run = attribute + LittleEndian.getUInt16(image, attribute + 0x20);
        // The highest byte of the cluster, which puts it after the end of the volume
        image[run + (image[run] & 0xf) + (image[run] >> 4)] = 0x7f;

        assertFails("readable/recalled.txt", 0, "reparse point");
        assertReads("readable/recalled.txt", 81920, "written since ***");
    }

    @Test
    public void testReparsePointLostFromADamagedRecordFails() throws Exception {
        int record = getRecord("unreadable/recalled-short-format.txt");
        int attribute = findAttribute(record, REPARSE_POINT);
        // Not resident, with its data runs outside the record, so the attributes end before the reparse point
        image[attribute + 8] = 1;
        LittleEndian.setInt16(image, attribute + 0x20, 0xfff0);

        assertFails("unreadable/recalled-short-format.txt", 0, "the reparse point is missing");

        // Without the flag there never was one, so the file is just sparse
        clearReparsePointFlag(record);
        assertReads("unreadable/recalled-short-format.txt", 0, "\0\0\0\0");
    }

    @Test
    public void testReparsePointWithADamagedHeaderFails() throws Exception {
        byte[] original = image.clone();
        int attribute = findAttribute(getRecord("readable/short-format.txt"), REPARSE_POINT);
        for (int field : new int[] {0, 4}) {
            for (int value : new int[] {0, 0xc1, 0x10000}) {
                image = original.clone();
                LittleEndian.setInt32(image, attribute + field, value);
                assertFails("readable/short-format.txt", 0, "the reparse point is missing");
            }
        }
    }

    @Test
    public void testReparsePointDamagedIntoADataAttributeFails() throws Exception {
        int attribute = findAttribute(getRecord("readable/recalled-no-bitmap.txt"), REPARSE_POINT);
        assertThat(image[attribute + 8], is((byte) 0));
        LittleEndian.setInt32(image, attribute, DATA);

        assertFails("readable/recalled-no-bitmap.txt", 0, "the reparse point is missing");
    }

    @Test
    public void testDamagedReparsePointDoesNotMatterIfNothingIsSparse() throws Exception {
        int value = findAttributeValue(getRecord("readable/all-allocated.bin"), REPARSE_POINT);
        Arrays.fill(image, value, value + 16, (byte) 0);

        assertReads("readable/all-allocated.bin", 0, "all-allocated line 000000");
        assertReads("readable/all-allocated.bin", 8192, "\0\0\0\0");
    }

    @Test
    public void testUnknownReparseFormatStillReadsWhatTheFileHolds() throws Exception {
        int value = findAttributeValue(getRecord("readable/recalled.txt"), REPARSE_POINT);
        image[value + 8] = 0x55;

        assertFails("readable/recalled.txt", 0, "unsupported dedup reparse format");
        assertReads("readable/recalled.txt", 81920, "written since ***");
        // Allocated along with it, but never written
        assertFails("readable/recalled.txt", 86016, "unsupported dedup reparse format");
    }

    private void clearReparsePointFlag(int record) {
        int flags = findAttributeValue(record, STANDARD_INFORMATION) + 0x20;
        LittleEndian.setInt32(image, flags, LittleEndian.getInt32(image, flags) & ~0x400);
    }
}
