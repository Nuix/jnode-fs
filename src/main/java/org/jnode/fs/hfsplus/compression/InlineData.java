package org.jnode.fs.hfsplus.compression;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.attributes.AttributeData;

/**
 * The decoded data of a file compressed in its decmpfs attribute (types 1, 3 and 7).
 */
final class InlineData {

    /**
     * The most bytes one stored byte can decode to: zlib's limit, which is above LZVN's.
     */
    private static final long MAX_EXPANSION = 1032;

    /**
     * The longest compressed attribute read, a limit of this reader. macOS writes at most 3,802 bytes, its
     * {@code MAX_DECMPFS_XATTR_SIZE}, and puts anything longer in the resource fork.
     */
    private static final int MAX_ATTRIBUTE_LENGTH = 128 * 1024;

    private InlineData() {
    }

    /**
     * Gets how many bytes are stored after the header, from the size the attribute says it has. An attribute much
     * longer than macOS writes is damaged: it is cut, so that its whole size is not allocated.
     *
     * @param attributeData the attribute.
     * @return the number of bytes; negative if the attribute is shorter than the header.
     */
    static int getStoredLength(AttributeData attributeData) {
        return (int) Math.max(0, Math.min(attributeData.getSize(), MAX_ATTRIBUTE_LENGTH)) - DecmpfsDiskHeader.LENGTH;
    }

    /**
     * Reads what is stored after the header.
     *
     * @param fs the file system.
     * @param attributeData the attribute.
     * @return the data; its position is not set.
     * @throws IOException if it cannot be read.
     */
    static ByteBuffer readStored(HfsPlusFileSystem fs, AttributeData attributeData) throws IOException {
        ByteBuffer stored = ByteBuffer.allocate(getStoredLength(attributeData));
        attributeData.read(fs, DecmpfsDiskHeader.LENGTH, stored);
        return stored;
    }

    /**
     * Allocates the buffer to decode into: as long as the header says the data is, but no longer than what is stored
     * can decode to, since a damaged header can say any size.
     *
     * @param size the size of the data, as the header says.
     * @param storedLength the number of bytes stored.
     * @return the buffer.
     * @throws IOException if the size is negative.
     */
    static ByteBuffer allocate(long size, int storedLength) throws IOException {
        if (size < 0) {
            throw new IOException("The size in the header is damaged: " + size);
        }
        return ByteBuffer.allocate((int) Math.min(size, storedLength * MAX_EXPANSION));
    }

    /**
     * Copies part of the data through a view of its own, so reads can run at once. A read that starts in the buffer and
     * goes on past it, up to the size in the header, gets zeros there. One that starts past it fails: the buffer is
     * then as long as the stored data can decode to, so the size is damaged, and could make a file of zeros of any
     * length.
     *
     * @param data the buffer.
     * @param size the size of the data, as the header says.
     * @param fileOffset where to read.
     * @param dest where to copy to; what is left of it at the end of the data is not touched.
     * @throws IOException if the offset is past the buffer, but not past the size.
     * @throws IllegalArgumentException if the offset is negative or past the size.
     */
    static void read(ByteBuffer data, long size, long fileOffset, ByteBuffer dest) throws IOException {
        if (fileOffset < 0 || fileOffset > size) {
            throw new IllegalArgumentException("Offset " + fileOffset + " is not in the data's " + size + " bytes");
        }
        if (fileOffset >= data.capacity() && fileOffset < size) {
            throw new IOException("Offset " + fileOffset + " is past the " + data.capacity()
                + " bytes the stored data can decode to: the size in the header, " + size + ", is damaged");
        }
        ByteBuffer view = data.duplicate();
        view.clear();
        view.limit((int) Math.min(view.capacity(), size));
        view.position((int) Math.min(fileOffset, view.limit()));
        view.limit((int) Math.min(view.limit(), (long) view.position() + dest.remaining()));
        long missing = Math.min(size - fileOffset, dest.remaining()) - view.remaining();
        dest.put(view);
        for (long i = 0; i < missing; i++) {
            dest.put((byte) 0);
        }
    }
}
