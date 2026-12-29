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
 * <p>Data that does not decode throws on the first read; later reads give what decoded before the damage, and zeros
 * after it, with a warning. Data that decodes to less than the header says is given the same way, without a failure
 * first.</p>
 *
 * <p>An attribute longer than 128 KiB, far more than macOS writes, is cut to that. A read that starts past 1032 times
 * the stored length, more than it can decode to, fails, whatever size the header gives.</p>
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
     * Logs data that reads as zeros.
     */
    private final DamagedDataLog damagedDataLog;

    /**
     * Creates a new instance, for a file that is not known: damage is logged without its CNID.
     *
     * @param attributeData the attribute data to read from.
     * @param decmpfsDiskHeader the decompression header.
     */
    public AttributeZlibCompression(AttributeData attributeData, DecmpfsDiskHeader decmpfsDiskHeader) {
        this(null, attributeData, decmpfsDiskHeader);
    }

    /**
     * Creates a new instance.
     *
     * @param file the file, for the log.
     * @param attributeData the attribute data to read from.
     * @param decmpfsDiskHeader the decompression header.
     */
    public AttributeZlibCompression(HfsPlusFile file, AttributeData attributeData,
                                    DecmpfsDiskHeader decmpfsDiskHeader) {
        this.damagedDataLog = new DamagedDataLog(file);
        this.attributeData = attributeData;
        this.decmpfsDiskHeader = decmpfsDiskHeader;
    }

    @Override
    public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException {
        ByteBuffer data = uncompressed;
        if (data == null) {
            ByteBuffer compressed = InlineData.readStored(fs, attributeData);
            data = InlineData.allocate(decmpfsDiskHeader.getUncompressedSize(), compressed.capacity());

            try {
                int decoded;
                if (compressed.array()[0] == (byte) 0xff) {
                    // 0xff seems to be a marker for uncompressed data. Skip this byte any just copy the data out.
                    // I have no idea why they didn't use 'CMP_Type1' which is meant for uncompressed data according to
                    // the headers
                    compressed.position(1);
                    // A damaged size can be less than what is stored: keep what fits
                    compressed.limit(Math.min(compressed.capacity(), 1 + data.capacity()));
                    decoded = compressed.remaining();
                    data.put(compressed);
                } else {
                    Inflater inflater = new Inflater();
                    inflater.setInput(compressed.array());

                    try {
                        decoded = inflater.inflate(data.array());
                    } catch (DataFormatException e) {
                        throw new IllegalStateException("Error uncompressing data", e);
                    } finally {
                        inflater.end();
                    }
                }
                damagedDataLog.logIfShort(decoded, decmpfsDiskHeader.getUncompressedSize());
                uncompressed = data;
            } catch (RuntimeException e) {
                uncompressed = data;
                damagedDataLog.log("the data does not decode, and later reads give what decoded before the damage");
                throw e;
            }
        }

        InlineData.read(data, decmpfsDiskHeader.getUncompressedSize(), fileOffset, dest);
    }

    /**
     * The factory for this compression type.
     */
    public static class Factory implements HfsPlusCompressionFactory {
        @Override
        public HfsPlusCompression createDecompressor(HfsPlusFile file, AttributeData attributeData,
                                                     DecmpfsDiskHeader decmpfsDiskHeader) {
            return new AttributeZlibCompression(file, attributeData, decmpfsDiskHeader);
        }
    }
}