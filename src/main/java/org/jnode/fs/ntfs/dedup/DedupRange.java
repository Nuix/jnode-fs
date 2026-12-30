package org.jnode.fs.ntfs.dedup;

import org.jnode.util.LittleEndian;

/**
 * A range of a deduplicated file, and where the stream map listing its chunks is. A large file has several, of about
 * 1 GiB each.
 *
 * <pre>
 * 0x00  u32  stream map record ID
 * 0x04  u32  stream container ID
 * 0x08  u32  offset of the record in the container
 * 0x0c  u32  container generation
 * 0x30  u64  end of the range in the file     (not in the short reparse format)
 * 0x38  u64  start of the range in the file   (not in the short reparse format)
 * </pre>
 */
final class DedupRange {

    /**
     * The size of a full entry.
     */
    static final int SIZE = 0x40;

    /**
     * The size of the part that locates the stream map, which is all the short reparse format holds.
     */
    static final int LOCATION_SIZE = 0x10;

    private final DedupRecordLocation streamMap;
    private final long start;
    private final long end;

    private DedupRange(DedupRecordLocation streamMap, long start, long end) {
        this.streamMap = streamMap;
        this.start = start;
        this.end = end;
    }

    /**
     * Reads a full entry.
     */
    static DedupRange read(byte[] data, int offset) {
        return new DedupRange(DedupRecordLocation.read(data, offset),
            LittleEndian.getInt64(data, offset + 0x38), LittleEndian.getInt64(data, offset + 0x30));
    }

    /**
     * Reads an entry of the short reparse format, whose only range is the whole file.
     */
    static DedupRange readShort(byte[] data, int offset, long fileSize) {
        return new DedupRange(DedupRecordLocation.read(data, offset), 0, fileSize);
    }

    DedupRecordLocation getStreamMap() {
        return streamMap;
    }

    long getStart() {
        return start;
    }

    long getEnd() {
        return end;
    }

    @Override
    public String toString() {
        return "range " + start + "-" + end + " with stream map " + streamMap;
    }
}
