package org.jnode.fs.hfsplus.attributes;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.HfsPlusForkData;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.extent.ExtentDescriptor;
import org.jnode.util.BigEndian;

/**
 * Attribute data stored in blocks of its own ('HFSPlusAttrForkData'), as macOS stores an attribute too long for the
 * attributes file.
 *
 * <p>Known limit: the ninth and later extents of a fragmented attribute, which the attributes file holds in records of
 * their own ('HFSPlusAttrExtents'), are not read, so {@link Attributes#getAttribute} fails for such an attribute.</p>
 *
 * <p>Known limit: damage that the record does not show cannot be told, such as an extent that starts elsewhere in the
 * volume, or extents that overlap. A read then gives other bytes of the volume.</p>
 *
 * @author Luke Quinane
 */
public class AttributeForkData extends AttributeData {

    /**
     * Where the fork data is in the record: after the record's type and 4 reserved bytes.
     */
    private static final int FORK_OFFSET = 8;

    /**
     * The fork data containing the attribute data.
     */
    private HfsPlusForkData fork;

    /**
     * Reads in attribute fork data.
     *
     * @param cnid the associated node ID.
     * @param source the source buffer to read from.
     * @param offset the offset to read from.
     */
    public AttributeForkData(CatalogNodeId cnid, byte[] source, int offset) {
        recordType = BigEndian.getUInt32(source, offset);
        fork = new HfsPlusForkData(cnid, false, source, offset + FORK_OFFSET);
    }

    @Override
    public long getSize() {
        return fork.getTotalSize();
    }

    /**
     * Checks that the record locates all of the attribute inside the volume, so that a caller can allocate its size:
     * that can still be as long as the volume.
     *
     * @param fs the file system.
     * @throws IOException if it does not: the record is damaged, or the attribute has more than 8 extents.
     */
    void checkLocated(HfsPlusFileSystem fs) throws IOException {
        checkLocated(fs, getSize());
    }

    /**
     * Checks the extents up to the one that holds the end; the place of one after it does no harm. The first extent
     * without blocks ends the list.
     */
    private void checkLocated(HfsPlusFileSystem fs, long end) throws IOException {
        int blockSize = fs.getVolumeHeader().getBlockSize();
        long totalBlocks = fs.getVolumeHeader().getTotalBlocks();
        long deviceLength = fs.getApi().getLength();
        checkTotal();
        long blocks = 0;
        for (ExtentDescriptor extent : fork.getExtents()) {
            if (extent.getBlockCount() == 0 || blocks * blockSize >= end) {
                break;
            }
            blocks += extent.getBlockCount();
            // The volume's header can be damaged too, so its number of blocks is not enough
            if (extent.isEmpty() || extent.getNext() > totalBlocks || blocks > totalBlocks
                || extent.getNext() * blockSize > deviceLength || blocks * blockSize > deviceLength) {
                throw new IOException("The attribute's record has a damaged extent: " + extent + " on a volume of "
                    + totalBlocks + " blocks, " + deviceLength + " bytes");
            }
        }
        if (end < 0 || end > blocks * blockSize) {
            throw new IOException("The attribute's record locates only " + blocks * blockSize + " bytes of it, not "
                + end + "; if it has more than " + fork.getExtents().length + " extents, the others are not read");
        }
    }

    /**
     * Checks that several extents do not have more blocks than the record's total: one of them is then too long, and
     * the data after it would be misplaced. With only one, nothing is, whatever the total.
     */
    private void checkTotal() throws IOException {
        long blocks = 0;
        int count = 0;
        for (ExtentDescriptor extent : fork.getExtents()) {
            if (extent.getBlockCount() == 0) {
                break;
            }
            blocks += extent.getBlockCount();
            count++;
        }
        if (count > 1 && blocks > fork.getTotalBlocks()) {
            throw new IOException("The attribute's record has " + blocks + " blocks in its extents, more "
                + "than its total of " + fork.getTotalBlocks());
        }
    }

    /**
     * Reads from the record's own extents only: {@link HfsPlusForkData#read} goes on in the overflow extents of the
     * file's resource fork.
     *
     * @throws IOException if it cannot be read, or part of it is outside the attribute.
     */
    @Override
    public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException {
        long end = fileOffset + dest.remaining();
        if (fileOffset < 0 || end > getSize()) {
            throw new IOException("Bytes " + fileOffset + " to " + end + " are not in the attribute's " + getSize());
        }
        checkLocated(fs, end);
        int blockSize = fs.getVolumeHeader().getBlockSize();
        int limit = dest.limit();
        long offset = fileOffset;
        try {
            for (ExtentDescriptor extent : fork.getExtents()) {
                long length = extent.getSize(blockSize);
                if (dest.position() == limit) {
                    break;
                }
                if (offset < length) {
                    dest.limit((int) Math.min(limit, dest.position() + length - offset));
                    fs.getApi().read(extent.getStartOffset(blockSize) + offset, dest);
                    offset = 0;
                } else {
                    offset -= length;
                }
            }
        } finally {
            dest.limit(limit);
        }
    }

    @Override
    public String toString() {
        return String.format("fork-attribute:[%s]", fork);
    }
}
