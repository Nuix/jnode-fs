package org.jnode.fs.ntfs;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.jnode.fs.FSFile;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.util.LittleEndian;
import org.junit.Before;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * Damages {@code ntfs-dedup.raw}, a small volume with deduplicated files, in memory and reads its files.
 */
public abstract class NTFSDedupDamagedImageTestCase {

    static final int MFT_OFFSET = 0x4000;
    static final int RECORD_SIZE = 1024;
    static final int STANDARD_INFORMATION = 0x10;
    static final int DATA = 0x80;
    static final int REPARSE_POINT = 0xc0;
    static final int INDEX_ROOT = 0x90;
    static final int END = 0xffffffff;

    byte[] image;

    @Before
    public void setUp() throws Exception {
        image = FileSystemTestUtils.readImage("org/jnode/fs/ntfs/ntfs-dedup.raw");
    }

    NTFSFileSystem open() throws Exception {
        return NTFSDedupTestFiles.open(image);
    }

    void assertReads(String path, long offset, String text) throws Exception {
        assertThat(read(path, offset, text.length()), is(text));
    }

    void assertFails(String path, long offset, String message) {
        IOException e = assertThrows(IOException.class, () -> read(path, offset, 100));
        assertThat(e.getMessage(), containsString(message));
    }

    String read(String path, long offset, int length) throws Exception {
        FSFile file = NTFSDedupTestFiles.getFile(open(), path);
        ByteBuffer buffer = ByteBuffer.allocate(length);
        file.read(offset, buffer);
        return new String(buffer.array(), StandardCharsets.US_ASCII);
    }

    /**
     * Gets the offset in the image of a file's MFT record.
     */
    int getRecord(String path) throws Exception {
        NTFSEntry entry = (NTFSEntry) NTFSDedupTestFiles.getEntry(open(), path);
        return MFT_OFFSET + (int) entry.getFileRecord().getReferenceNumber() * RECORD_SIZE;
    }

    int findAttribute(int record, int type) {
        int offset = record + LittleEndian.getUInt16(image, record + 0x14);
        while (LittleEndian.getInt32(image, offset) != type) {
            offset += LittleEndian.getInt32(image, offset + 4);
        }
        return offset;
    }

    int findAttributeValue(int record, int type) {
        int offset = findAttribute(record, type);
        if (image[offset + 8] == 0) {
            return offset + LittleEndian.getUInt16(image, offset + 0x14);
        }
        // The first data run: the sizes of its two numbers, its length, and its cluster
        int run = offset + LittleEndian.getUInt16(image, offset + 0x20);
        int cluster = 0;
        for (int i = image[run] >> 4; i > 0; i--) {
            cluster = cluster << 8 | image[run + (image[run] & 0xf) + i] & 0xff;
        }
        return cluster * 4096;
    }

    int findRootIndexBlock() {
        for (int offset = indexOf("INDX".getBytes(StandardCharsets.US_ASCII), 0); ; offset += 4096) {
            offset = indexOf("INDX".getBytes(StandardCharsets.US_ASCII), offset);
            int entry = offset + 0x18 + LittleEndian.getInt32(image, offset + 0x18);
            // A file name starts with the reference of its directory
            if (LittleEndian.getInt32(image, entry + 0x10) == MasterFileTable.SystemFiles.ROOT) {
                return offset;
            }
        }
    }

    int indexOf(byte[] value, int start) {
        for (int i = start; i < image.length - value.length; i++) {
            if (Arrays.equals(Arrays.copyOfRange(image, i, i + value.length), value)) {
                return i;
            }
        }
        throw new AssertionError("not found");
    }
}
