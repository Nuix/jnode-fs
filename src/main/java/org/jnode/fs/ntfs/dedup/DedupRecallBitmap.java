package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.util.zip.CRC32;
import org.jnode.util.LittleEndian;

/**
 * The blocks of a deduplicated file that were written after it was optimised ("recalled"), so are in the file's own
 * data attribute. From the {@code RbRp} property block:
 *
 * <pre>
 * 0  version (1)
 * 1  log2 of the block size
 * 2  depth: 0 if the bitmap is property 6, otherwise property 6 is the root of pages elsewhere on the volume
 * 6  one bit for each block, lowest bit first, then a CRC-32. Missing if nothing was recalled.
 * 7  not zero for an older layout of property 6
 * </pre>
 */
final class DedupRecallBitmap {

    private static final int VERSION = 0;
    private static final int BLOCK_SHIFT = 1;
    private static final int DEPTH = 2;
    private static final int BITMAP = 6;
    private static final int OLD_LAYOUT = 7;

    private static final int CRC_SIZE = 4;
    private static final int MIN_BLOCK_SHIFT = 9;
    private static final int MAX_BLOCK_SHIFT = 20;

    private final byte[] data;
    private final int start;
    private final long blockCount;
    private final int blockShift;

    /**
     * Reads the bitmap.
     *
     * @throws IOException if it is damaged, or is not held in the reparse point.
     */
    DedupRecallBitmap(DedupPropertyBlock block, byte[] data) throws IOException {
        long version = value(block, data, VERSION);
        long shift = value(block, data, BLOCK_SHIFT);
        long depth = value(block, data, DEPTH);
        long oldLayout = block.getSize(OLD_LAYOUT) == 0 ? 0 : value(block, data, OLD_LAYOUT);
        if (version != 1 || depth != 0 || oldLayout != 0 || shift < MIN_BLOCK_SHIFT || shift > MAX_BLOCK_SHIFT) {
            throw new IOException("unsupported dedup recall bitmap: version " + version + ", depth " + depth +
                ", block shift " + shift + ", old layout " + oldLayout);
        }

        this.data = data;
        this.blockShift = (int) shift;

        int size = block.getSize(BITMAP);
        if (size == 0) {
            this.start = 0;
            this.blockCount = 0;
            return;
        }

        this.start = block.getOffset(BITMAP, CRC_SIZE);
        this.blockCount = (size - CRC_SIZE) * 8L;

        CRC32 crc = new CRC32();
        crc.update(data, start, size - CRC_SIZE);
        if (crc.getValue() != LittleEndian.getUInt32(data, start + size - CRC_SIZE)) {
            throw new IOException("the dedup recall bitmap does not match its checksum");
        }
    }

    private static long value(DedupPropertyBlock block, byte[] data, int index) throws IOException {
        return LittleEndian.getUInt32(data, block.getOffset(index, 4));
    }

    /**
     * Checks whether the file's own data attribute holds the byte at an offset.
     */
    boolean isRecalled(long offset) {
        long index = offset >> blockShift;
        return index < blockCount && (data[start + (int) (index >> 3)] >> (index & 7) & 1) != 0;
    }

    /**
     * Gets the end of the block holding an offset: {@link #isRecalled} is the same up to there.
     */
    long getBlockEnd(long offset) {
        return ((offset >> blockShift) + 1) << blockShift;
    }
}
