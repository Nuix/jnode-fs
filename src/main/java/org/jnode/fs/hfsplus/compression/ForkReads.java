package org.jnode.fs.hfsplus.compression;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.HfsPlusForkData;
import org.jnode.fs.util.FSUtils;

/**
 * Reads from a resource fork whose lengths come from the fork itself, and may be damaged: memory is only taken for a
 * long read once the fork is known to reach that far.
 */
final class ForkReads {

    /**
     * The longest read made without checking first that the fork reaches that far.
     */
    private static final int UNCHECKED_LENGTH = 0x20000;

    private ForkReads() {
    }

    /**
     * Reads a compressed chunk. Of one longer than {@code maxLength}, only that much is kept: its length is damaged.
     *
     * @param fs the file system.
     * @param fork the fork.
     * @param offset the offset of the chunk.
     * @param length the length of the chunk, as the fork says.
     * @param maxLength the most to keep.
     * @return the data, positioned at its start.
     * @throws IOException if it cannot be read, or the fork ends before the chunk does.
     */
    static ByteBuffer readChunk(HfsPlusFileSystem fs, HfsPlusForkData fork, long offset, long length, int maxLength)
        throws IOException {
        if (length < 0) {
            throw new IOException("The chunk at " + offset + " has a damaged length: " + length);
        }
        if (length > maxLength) {
            checkReaches(fs, fork, offset + length);
        }
        return read(fs, fork, offset, (int) Math.min(length, maxLength));
    }

    /**
     * Reads a table in full. A table longer than its file needs, whose end the fork does reach, is not told apart: a
     * crafted image can make this as large as the fork.
     *
     * @param fs the file system.
     * @param fork the fork.
     * @param offset the offset of the table.
     * @param length the length of the table, as the fork says.
     * @return the data, positioned at its start.
     * @throws IOException if it cannot be read, or the fork ends before the table does.
     */
    static ByteBuffer readTable(HfsPlusFileSystem fs, HfsPlusForkData fork, long offset, long length)
        throws IOException {
        if (length > UNCHECKED_LENGTH) {
            checkReaches(fs, fork, offset + length);
        }
        return read(fs, fork, offset, FSUtils.checkedCast(length));
    }

    private static ByteBuffer read(HfsPlusFileSystem fs, HfsPlusForkData fork, long offset, int length)
        throws IOException {
        ByteBuffer data = ByteBuffer.allocate(length);
        fork.read(fs, offset, data);
        data.rewind();
        return data;
    }

    /**
     * Reads the byte before the end, which fails as the whole read would if the fork does not reach it.
     */
    private static void checkReaches(HfsPlusFileSystem fs, HfsPlusForkData fork, long end) throws IOException {
        fork.read(fs, end - 1, ByteBuffer.allocate(1));
    }
}
