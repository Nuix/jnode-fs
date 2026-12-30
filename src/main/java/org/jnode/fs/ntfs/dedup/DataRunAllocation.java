package org.jnode.fs.ntfs.dedup;

import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import org.jnode.fs.ntfs.FileRecord;
import org.jnode.fs.ntfs.attribute.NTFSAttribute;
import org.jnode.fs.ntfs.attribute.NTFSNonResidentAttribute;
import org.jnode.fs.ntfs.datarun.DataRun;
import org.jnode.fs.ntfs.datarun.DataRunInterface;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The allocated parts of a file's unnamed data attribute, from its data runs. The runs are read when first needed, as
 * most deduplicated files have a recall bitmap that says more.
 */
final class DataRunAllocation implements DedupStream.Allocation {

    private static final Logger log = LoggerFactory.getLogger(DataRunAllocation.class);

    private static final class Run {
        private final long end;
        private final boolean allocated;

        Run(long end, boolean allocated) {
            this.end = end;
            this.allocated = allocated;
        }
    }

    private final FileRecord file;

    /** The runs by their start. */
    private TreeMap<Long, Run> runs;

    DataRunAllocation(FileRecord file) {
        this.file = file;
    }

    @Override
    public boolean isAllocated(long offset) {
        Run run = find(offset);
        return run != null && run.allocated;
    }

    @Override
    public boolean isKnown(long offset) {
        return find(offset) != null;
    }

    @Override
    public long getEnd(long offset) {
        Run run = find(offset);
        if (run != null) {
            return run.end;
        }
        Long next = getRuns().higherKey(offset);
        return next == null ? Long.MAX_VALUE : next;
    }

    /**
     * Checks whether everything before an offset is allocated.
     */
    boolean isAllocatedUpTo(long end) {
        long offset = 0;
        while (offset < end && isAllocated(offset)) {
            offset = getEnd(offset);
        }
        return offset >= end;
    }

    private Run find(long offset) {
        Map.Entry<Long, Run> run = getRuns().floorEntry(offset);
        return run != null && offset < run.getValue().end ? run.getValue() : null;
    }

    private synchronized TreeMap<Long, Run> getRuns() {
        if (runs == null) {
            TreeMap<Long, Run> found = new TreeMap<>();
            long allocatedSize = Long.MAX_VALUE;
            Iterator<NTFSAttribute> attributes = file.findAttributesByTypeAndName(NTFSAttribute.Types.DATA, null);
            while (attributes.hasNext()) {
                NTFSAttribute attribute = attributes.next();
                if (attribute.isResident()) {
                    // After data runs it is not the content, but another attribute whose type is damaged
                    found.putIfAbsent(0L, new Run(Long.MAX_VALUE, true));
                } else {
                    if (found.isEmpty()) {
                        // Only the first one has it. It counts the sparse runs too.
                        allocatedSize = ((NTFSNonResidentAttribute) attribute).getAttributeAllocatedSize();
                    }
                    addRuns((NTFSNonResidentAttribute) attribute, found);
                }
            }
            long end = found.isEmpty() ? allocatedSize : found.lastEntry().getValue().end;
            if (end > allocatedSize || end < allocatedSize && file.isAttributeListIncomplete()) {
                // The length of a run is damaged, or some runs are lost, so the ones after it are not where they seem to be
                log.warn("The data runs of deduplicated file {} do not match its size, so are not used", file.getReferenceNumber());
                found.clear();
            }
            runs = found;
        }
        return runs;
    }

    private void addRuns(NTFSNonResidentAttribute attribute, TreeMap<Long, Run> found) {
        long clusterSize = file.getVolume().getClusterSize();
        for (DataRunInterface run : attribute.getDataRuns()) {
            long start = run.getFirstVcn() * clusterSize;
            boolean sparse = run instanceof DataRun && ((DataRun) run).isSparse();
            found.put(start, new Run((run.getLastVcn() + 1) * clusterSize, !sparse));
        }
    }
}
