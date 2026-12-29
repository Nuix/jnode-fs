package org.jnode.fs.hfsplus.compression;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.jnode.fs.hfsplus.HfsPlusFile;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.attributes.AttributeData;

/**
 * Attribute stored 'compressed' data 'Type 1'. Type 1 is no-compression, i.e. data is just stored.
 *
 * @author Luke Quinane
 */
public class AttributeType1Compression implements HfsPlusCompression {

    /**
     * The attribute data to read in.
     */
    private final AttributeData attributeData;

    /**
     * The copy of the data, set once read, or once reading it failed: later reads then get what was read before the
     * failure, and zeros after it. Each read takes its own view of it.
     */
    private volatile ByteBuffer uncompressed;

    /**
     * Creates a new instance.
     *
     * @param attributeData the attribute data to read from.
     */
    public AttributeType1Compression(AttributeData attributeData) {
        this.attributeData = attributeData;
    }

    @Override
    public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException {
        ByteBuffer data = uncompressed;
        if (data == null) {
            // 'Type1' is no compression, just copy the data out
            data = ByteBuffer.allocate((int) attributeData.getSize() - DecmpfsDiskHeader.LENGTH);
            try {
                attributeData.read(fs, DecmpfsDiskHeader.LENGTH, data);
            } finally {
                uncompressed = data;
            }
        }

        ByteBuffer view = data.duplicate();
        view.clear();
        view.position((int) fileOffset);
        view.limit(Math.min(view.capacity(), view.position() + dest.remaining()));
        dest.put(view);
    }

    /**
     * The factory for this compression type.
     */
    public static class Factory implements HfsPlusCompressionFactory {
        @Override
        public HfsPlusCompression createDecompressor(HfsPlusFile file, AttributeData attributeData,
                                                     DecmpfsDiskHeader decmpfsDiskHeader) {
            return new AttributeType1Compression(attributeData);
        }
    }
}
