package org.jnode.fs.ntfs.dedup;

import java.util.Objects;
import org.jnode.util.LittleEndian;

/**
 * Where a record is in the chunk store: its container, and its ID and offset there. The chunk store records use the same
 * 16 bytes for a stream map as for a chunk.
 */
final class DedupRecordLocation {

    private final long recordId;
    private final long containerId;
    private final long offset;
    private final long generation;

    private DedupRecordLocation(long recordId, long containerId, long offset, long generation) {
        this.recordId = recordId;
        this.containerId = containerId;
        this.offset = offset;
        this.generation = generation;
    }

    static DedupRecordLocation read(byte[] data, int position) {
        return new DedupRecordLocation(LittleEndian.getUInt32(data, position), LittleEndian.getUInt32(data, position + 4),
            LittleEndian.getUInt32(data, position + 8), LittleEndian.getUInt32(data, position + 12));
    }

    long getRecordId() {
        return recordId;
    }

    long getContainerId() {
        return containerId;
    }

    /**
     * Gets where the record was when this was written. Garbage collection can move it.
     */
    long getOffset() {
        return offset;
    }

    /**
     * Gets the generation of the container when this was written. Garbage collection can replace it with a later one.
     */
    long getGeneration() {
        return generation;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof DedupRecordLocation)) {
            return false;
        }
        DedupRecordLocation that = (DedupRecordLocation) other;
        return recordId == that.recordId && containerId == that.containerId && offset == that.offset &&
            generation == that.generation;
    }

    @Override
    public int hashCode() {
        return Objects.hash(recordId, containerId, offset, generation);
    }

    @Override
    public String toString() {
        return String.format("%d at 0x%x of container %08x.%08x", recordId, offset, containerId, generation);
    }
}
