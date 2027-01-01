package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.jnode.util.LittleEndian;

/**
 * The chunks that make up a range of a file, in file order. The payload of a stream map record is {@code Smap}, four
 * version bytes, then an entry for each chunk:
 *
 * <pre>
 * 0x00       where the chunk is ({@link DedupRecordLocation}); a record ID of zero ends the map
 * 0x10  u64  end of the chunk in the file
 * 0x18       first 32 bytes of the SHA-512 of the chunk's data
 * </pre>
 *
 * <p>The entries stay in their stored form, as a map can have many thousands.</p>
 */
final class DedupStreamMap {

    private static final int HEADER_SIZE = 8;
    private static final int ENTRY_SIZE = 0x40;
    private static final int END_OFFSET = 0x10;
    private static final int HASH_OFFSET = 0x18;
    private static final int HASH_SIZE = 32;

    private final byte[] payload;
    private final long start;
    private final int count;

    /**
     * Opens a stream map. If an entry is damaged the map ends before it, so the chunks up to there can still be read.
     *
     * @param payload the record's payload.
     * @param start   the offset in the file of the first chunk.
     * @throws IOException if this is not a stream map.
     */
    DedupStreamMap(byte[] payload, long start) throws IOException {
        if (payload.length < HEADER_SIZE || !DedupRecord.hasSignature(payload, 0, "Smap")) {
            throw new IOException("the dedup stream map has no signature");
        }

        this.payload = payload;
        this.start = start;

        int entries = 0;
        long previousEnd = start;
        while (HEADER_SIZE + (entries + 1L) * ENTRY_SIZE <= payload.length) {
            if (LittleEndian.getUInt32(payload, entry(entries)) == 0 || getEnd(entries) <= previousEnd) {
                break;
            }
            previousEnd = getEnd(entries++);
        }
        this.count = entries;
    }

    /**
     * Checks that the last chunk ends where the range does. If the map ends before the end of its payload there is no telling,
     * so that is not a failure: an entry may be damaged, or overwritten with zeros, and the ones before it can still be read.
     */
    boolean isForRangeTo(long rangeEnd) {
        return count == 0 || HEADER_SIZE + (count + 1L) * ENTRY_SIZE <= payload.length || getEnd(count - 1) == rangeEnd;
    }

    /**
     * Finds the chunk holding an offset of the file.
     *
     * @return the chunk's index, or -1 if the map has no such chunk.
     */
    int find(long offset) {
        int low = 0;
        int high = count - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            if (offset >= getEnd(middle)) {
                low = middle + 1;
            } else if (offset < getStart(middle)) {
                high = middle - 1;
            } else {
                return middle;
            }
        }
        return -1;
    }

    /**
     * Gets the number of bytes the map takes in memory.
     */
    int getSize() {
        return payload.length;
    }

    long getStart(int index) {
        return index == 0 ? start : getEnd(index - 1);
    }

    long getEnd(int index) {
        return LittleEndian.getInt64(payload, entry(index) + END_OFFSET);
    }

    DedupRecordLocation getChunk(int index) {
        return DedupRecordLocation.read(payload, entry(index));
    }

    /**
     * Gets the hash that a chunk's data should have.
     */
    ByteBuffer getHash(int index) {
        // A copy, as a view would keep the whole map in memory
        int hash = entry(index) + HASH_OFFSET;
        return ByteBuffer.wrap(Arrays.copyOfRange(payload, hash, hash + HASH_SIZE));
    }

    private static int entry(int index) {
        return HEADER_SIZE + index * ENTRY_SIZE;
    }
}
