package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import org.jnode.util.LittleEndian;

/**
 * A block of numbered properties in a dedup reparse point. Offsets are from the signature.
 *
 * <pre>
 * 0x00  u32  signature
 * 0x04  u32  CRC-32 of the rest of the block
 * 0x08  u32  block size
 * 0x0e  u16  property count
 * 0x10       {u16 type, u16 size, u32 offset} for each property
 * </pre>
 */
final class DedupPropertyBlock {

    private static final int HEADER_SIZE = 0x10;
    private static final int PROPERTY_SIZE = 8;

    private final byte[] data;
    private final int start;
    private final int size;
    private final int count;
    private final String signature;

    /**
     * Opens a block. Its checksum is not checked, as {@link DedupReparseData} checks the one for all of the reparse point.
     *
     * @param data      the buffer holding the block.
     * @param start     the offset of the block.
     * @param available the number of bytes the block may use.
     * @param signature the four characters the block must start with.
     * @throws IOException if there is no such block, or it does not fit.
     */
    DedupPropertyBlock(byte[] data, int start, int available, String signature) throws IOException {
        if (available < HEADER_SIZE || !DedupRecord.hasSignature(data, start, signature)) {
            throw new IOException("the " + signature + " block of the dedup reparse point is missing");
        }

        long blockSize = LittleEndian.getUInt32(data, start + 8);
        this.count = LittleEndian.getUInt16(data, start + 0xe);
        if (blockSize > available || HEADER_SIZE + (long) count * PROPERTY_SIZE > blockSize) {
            throw new IOException("the " + signature + " block of the dedup reparse point is damaged: " + blockSize +
                " bytes with " + count + " properties, in " + available + " bytes");
        }

        this.data = data;
        this.start = start;
        this.size = (int) blockSize;
        this.signature = signature;
    }

    int getCount() {
        return count;
    }

    /**
     * Gets the size of a property, or zero if the block does not have it.
     */
    int getSize(int index) {
        return index < count ? LittleEndian.getUInt16(data, entry(index) + 2) : 0;
    }

    /**
     * Gets where a property's value is in the buffer.
     *
     * @param index   the property.
     * @param minimum the fewest bytes the value may have.
     * @throws IOException if the property is missing, too short, or not inside the block.
     */
    int getOffset(int index, int minimum) throws IOException {
        int length = getSize(index);
        long offset = index < count ? LittleEndian.getUInt32(data, entry(index) + 4) : 0;
        if (length < minimum || offset < HEADER_SIZE || offset + length > size) {
            throw new IOException("property " + index + " of the " + signature +
                " block of the dedup reparse point is missing or damaged");
        }
        return start + (int) offset;
    }

    private int entry(int index) {
        return start + HEADER_SIZE + index * PROPERTY_SIZE;
    }
}
