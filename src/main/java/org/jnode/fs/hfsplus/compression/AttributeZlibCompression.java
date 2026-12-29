package org.jnode.fs.hfsplus.compression;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import org.jnode.fs.hfsplus.HfsPlusFile;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.attributes.AttributeData;

/**
 * Attribute stored ZLIB compressed data.
 *
 * @author Luke Quinane
 */
public class AttributeZlibCompression implements HfsPlusCompression {

    /**
     * The attribute data to read in.
     */
    private final AttributeData attributeData;

    /**
     * The decompression header.
     */
    private final DecmpfsDiskHeader decmpfsDiskHeader;

    /**
     * The uncompressed copy of the data, set once decoded, or once decoding it failed: later reads then get what was
     * decoded before the damage, and zeros after it. Each read takes its own view of it.
     */
    private volatile ByteBuffer uncompressed;

    /**
     * Creates a new instance.
     *
     * @param attributeData the attribute data to read from.
     * @param decmpfsDiskHeader the decompression header.
     */
    public AttributeZlibCompression(AttributeData attributeData, DecmpfsDiskHeader decmpfsDiskHeader) {
        this.attributeData = attributeData;
        this.decmpfsDiskHeader = decmpfsDiskHeader;
    }

    @Override
    public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException {
        ByteBuffer data = uncompressed;
        if (data == null) {
            ByteBuffer compressed = ByteBuffer.allocate((int) attributeData.getSize() - DecmpfsDiskHeader.LENGTH);
            attributeData.read(fs, DecmpfsDiskHeader.LENGTH, compressed);
            data = ByteBuffer.allocate((int) decmpfsDiskHeader.getUncompressedSize());

            try {
                if (compressed.array()[0] == (byte) 0xff) {
                    // 0xff seems to be a marker for uncompressed data. Skip this byte any just copy the data out.
                    // I have no idea why they didn't use 'CMP_Type1' which is meant for uncompressed data according to
                    // the headers
                    compressed.position(1);
                    // A damaged size can be less than what is stored: keep what fits
                    compressed.limit(Math.min(compressed.capacity(), 1 + data.capacity()));
                    data.put(compressed);
                } else {
                    Inflater inflater = new Inflater();
                    inflater.setInput(compressed.array());

                    try {
                        inflater.inflate(data.array());
                    } catch (DataFormatException e) {
                        throw new IllegalStateException("Error uncompressing data", e);
                    }
                }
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
            return new AttributeZlibCompression(attributeData, decmpfsDiskHeader);
        }
    }
}