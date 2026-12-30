package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The content of a deduplicated file, as Windows reads it: what was written since the file was optimised comes from its
 * own data attribute, and the rest from the chunk store.
 *
 * <p>The recall bitmap says which is which. Without one, the only sign is which clusters the attribute has allocated. That is
 * not enough, as NTFS allocates more than is written and the excess reads as zeros. So an allocated block that holds data is
 * taken as written, and one that is all zeros fails to read, unless the chunk store has zeros there too.</p>
 */
public final class DedupStream {

    /**
     * Tells which parts of the file's data attribute have clusters allocated. The others are sparse.
     */
    interface Allocation {
        boolean isAllocated(long offset);

        /**
         * Tells whether the attribute says what is at an offset. It does not if part of its data runs cannot be read.
         */
        boolean isKnown(long offset);

        /**
         * Gets the end of the part holding an offset: the other methods say the same up to there.
         */
        long getEnd(long offset);
    }

    private static final Logger log = LoggerFactory.getLogger(DedupStream.class);

    /** The size of the blocks that are written to a file, whatever its cluster size: a page of memory. */
    private static final int BLOCK_SIZE = 4096;

    /** The largest chunk that Windows makes. */
    private static final int CHUNK_SIZE = 128 * 1024;

    private final DedupFileSource stored;
    private final Allocation allocation;
    private final DedupReparseData reparseData;
    private final DedupChunkStore store;
    private final IOException failure;
    private final TreeMap<Long, Long> damagedRanges = new TreeMap<>();

    /**
     * Creates the content of a file.
     *
     * @param stored      the file's data attribute.
     * @param allocation  the allocated parts of that attribute.
     * @param reparseData the file's reparse data, or {@code null} if it cannot be read.
     * @param store       the chunk store, or {@code null} if it cannot be found.
     * @param failure     why the reparse data or the store is missing, or {@code null} if neither is.
     */
    DedupStream(DedupFileSource stored, Allocation allocation, DedupReparseData reparseData, DedupChunkStore store,
                IOException failure) {
        this.stored = stored;
        this.allocation = allocation;
        this.reparseData = reparseData;
        this.store = store;
        this.failure = failure;
    }

    /**
     * Gets the size of the file.
     */
    public long getLength() {
        return stored.getLength();
    }

    /**
     * Gets the parts read so far that may be wrong. They were returned as they are. Either the chunk does not match its hash,
     * or the reparse point, which says what the chunks are, does not match its checksum. A part is at least a whole chunk, or
     * all that the damaged reparse point describes, even if less was read.
     *
     * @return the end of each part by its start, in file order.
     */
    public Map<Long, Long> getDamagedRanges() {
        synchronized (damagedRanges) {
            return Collections.unmodifiableMap(new TreeMap<>(damagedRanges));
        }
    }

    /**
     * Reads the file.
     *
     * @param offset     the offset into the file.
     * @param dest       the buffer to read into.
     * @param destOffset the offset into {@code dest}.
     * @param length     the number of bytes to read, not past the end of the file.
     * @throws IOException if part of the data cannot be found. It does not read as zeros, which would look like data.
     */
    public void read(long offset, byte[] dest, int destOffset, int length) throws IOException {
        if (offset < 0 || length > getLength() - offset) {
            throw new IOException(length + " bytes at " + offset + " are not in the file of " + getLength() + " bytes");
        }
        while (length > 0) {
            int count = readPart(offset, dest, destOffset, length);
            offset += count;
            destOffset += count;
            length -= count;
        }
    }

    /**
     * Gets how far to read what follows the part that was optimised. If the length of that part is in doubt, each step of the
     * way is checked for being allocated.
     */
    private long getStoredEnd(long offset) {
        // There is no recall bitmap if it is damaged, so the offset is after that part
        return reparseData.isDamaged() ? allocation.getEnd(offset) : Long.MAX_VALUE;
    }

    private int readPart(long offset, byte[] dest, int destOffset, int length) throws IOException {
        long optimisedLength = reparseData == null ? Long.MAX_VALUE : reparseData.getOptimisedLength();
        DedupRecallBitmap bitmap = reparseData == null ? null : reparseData.getRecallBitmap();

        if (offset >= optimisedLength && reparseData.isDamaged() && !allocation.isAllocated(offset)) {
            throw new IOException("cannot tell whether the file was deduplicated up to " + optimisedLength + " or further");
        }
        if (offset >= optimisedLength || bitmap != null && bitmap.isRecalled(offset)) {
            long end = offset;
            while (end < offset + length && end < optimisedLength && bitmap != null && bitmap.isRecalled(end)) {
                end = bitmap.getBlockEnd(end);
            }
            if (end >= optimisedLength) {
                end = getStoredEnd(offset);
            }
            int count = (int) Math.min(length, end - offset);
            stored.read(offset, dest, destOffset, count);
            if (offset >= optimisedLength && reparseData.isDamaged()) {
                addDamagedRange(offset, offset + count);
            }
            return count;
        }

        if (bitmap == null && !allocation.isKnown(offset)) {
            throw new IOException("cannot tell whether the data at " + offset + " was written to the file since it was " +
                "deduplicated, as its data runs are damaged");
        }
        if (bitmap == null && allocation.isAllocated(offset)) {
            int count = (int) Math.min(length, Math.min(allocation.getEnd(offset), optimisedLength) - offset);
            readAllocated(offset, dest, destOffset, count, optimisedLength);
            return count;
        }
        long end = bitmap != null ? getOptimisedEnd(bitmap, offset, length) : allocation.getEnd(offset);
        return readChunk(offset, dest, destOffset, (int) Math.min(length, Math.min(end, optimisedLength) - offset));
    }

    /**
     * Gets how far the chunk store can be used from an offset. It looks no further than one chunk, so that a long read does
     * not look through the whole bitmap for each chunk.
     */
    private static long getOptimisedEnd(DedupRecallBitmap bitmap, long offset, int length) {
        long wanted = offset + Math.min(length, CHUNK_SIZE);
        long end = offset;
        while (end < wanted && !bitmap.isRecalled(end)) {
            end = bitmap.getBlockEnd(end);
        }
        return end;
    }

    /**
     * Reads a part that the file has allocated, when nothing says which of its blocks were written.
     */
    private void readAllocated(long offset, byte[] dest, int destOffset, int length, long optimisedLength) throws IOException {
        stored.read(offset, dest, destOffset, length);

        int count;
        for (int done = 0; done < length; done += count) {
            long position = offset + done;
            count = (int) Math.min(length - done, BLOCK_SIZE - position % BLOCK_SIZE);
            if (isZeros(dest, destOffset + done, count) && isBlockZeros(position, count, optimisedLength)) {
                checkZeros(position, count);
            }
        }
    }

    /**
     * Checks whether the whole block holding an offset is zeros, given that the part of it that was read is.
     */
    private boolean isBlockZeros(long offset, int lengthRead, long optimisedLength) throws IOException {
        long blockStart = offset - offset % BLOCK_SIZE;
        long end = Math.min(blockStart + BLOCK_SIZE, Math.min(optimisedLength, getLength()));
        if (end - blockStart == lengthRead) {
            return true;
        }
        byte[] block = new byte[(int) (end - blockStart)];
        stored.read(blockStart, block, 0, block.length);
        return isZeros(block, 0, block.length);
    }

    /**
     * Fails unless the chunk store has zeros at an offset too.
     */
    private void checkZeros(long offset, int length) throws IOException {
        byte[] deduplicated = new byte[length];
        for (int done = 0; done < length; ) {
            done += readChunk(offset + done, deduplicated, done, length - done);
        }
        if (!isZeros(deduplicated, 0, length)) {
            throw new IOException("cannot tell whether the zeros at " + offset + " were written to the file since it was " +
                "deduplicated");
        }
    }

    private static boolean isZeros(byte[] data, int start, int length) {
        for (int i = start; i < start + length; i++) {
            if (data[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private int readChunk(long offset, byte[] dest, int destOffset, int length) throws IOException {
        if (failure != null) {
            throw new IOException(failure.getMessage(), failure);
        }

        DedupRange range = findRange(offset);
        DedupStreamMap map = store.getStreamMap(range);
        int index = map.find(offset);
        if (index < 0) {
            throw new IOException("no chunk is listed for offset " + offset + " in " + range);
        }

        DedupChunkStore.Chunk chunk = store.getChunk(map, index);
        if (reparseData.isDamaged()) {
            addDamagedRange(range.getStart(), range.getEnd());
        } else if (chunk.isDamaged()) {
            addDamagedRange(map.getStart(index), map.getEnd(index));
        }

        int chunkOffset = (int) (offset - map.getStart(index));
        int count = Math.min(length, chunk.getData().length - chunkOffset);
        System.arraycopy(chunk.getData(), chunkOffset, dest, destOffset, count);
        return count;
    }

    void addDamagedRange(long start, long end) {
        synchronized (damagedRanges) {
            Map.Entry<Long, Long> before = damagedRanges.floorEntry(start);
            if (before != null && before.getValue() >= end) {
                return;
            }
            if (damagedRanges.isEmpty()) {
                log.warn("The data at {}-{} of deduplicated {}, and maybe more of it, may be wrong, as it or the reparse point " +
                    "is damaged", start, end, stored);
            }

            // Joined with its neighbours, as a large file can have a million damaged chunks
            long joinedStart = before != null && before.getValue() >= start ? before.getKey() : start;
            long joinedEnd = end;
            Map.Entry<Long, Long> after = damagedRanges.higherEntry(joinedStart);
            while (after != null && after.getKey() <= joinedEnd) {
                joinedEnd = Math.max(joinedEnd, after.getValue());
                damagedRanges.remove(after.getKey());
                after = damagedRanges.higherEntry(joinedStart);
            }
            damagedRanges.put(joinedStart, joinedEnd);
        }
    }

    private DedupRange findRange(long offset) throws IOException {
        for (DedupRange range : reparseData.getRanges()) {
            if (offset >= range.getStart() && offset < range.getEnd()) {
                return range;
            }
        }
        throw new IOException("the dedup reparse point has no range for offset " + offset);
    }
}
