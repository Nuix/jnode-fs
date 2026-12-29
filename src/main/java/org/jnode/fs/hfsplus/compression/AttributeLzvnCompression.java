package org.jnode.fs.hfsplus.compression;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.jnode.fs.hfsplus.HfsPlusFile;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.attributes.AttributeData;

/**
 * Attribute stored LZVN compressed data.
 *
 * <p>Data that does not decode throws on the first read; later reads give what decoded before the damage, and zeros
 * after it, with a warning; up to 7 bytes at the damage can be of the stored data instead. Data that decodes to less
 * than the header says is given the same way, without a failure first.</p>
 *
 * <p>An attribute longer than 128 KiB, far more than macOS writes, is cut to that. A read that starts past 1032 times
 * the stored length, more than it can decode to, fails, whatever size the header gives.</p>
 *
 * @author Luke Quinane
 */
public class AttributeLzvnCompression implements HfsPlusCompression {

    /**
     * The LZVN end-of-stream op-code.
     */
    private static final byte LZVN_END_OF_STREAM = 0x06;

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
    public AttributeLzvnCompression(AttributeData attributeData, DecmpfsDiskHeader decmpfsDiskHeader) {
        this(null, attributeData, decmpfsDiskHeader);
    }

    /**
     * Creates a new instance.
     *
     * @param file the file, for the log.
     * @param attributeData the attribute data to read from.
     * @param decmpfsDiskHeader the decompression header.
     */
    public AttributeLzvnCompression(HfsPlusFile file, AttributeData attributeData,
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
                byte marker = compressed.array()[0];
                if (marker == LZVN_END_OF_STREAM || marker == (byte) 0xff) {
                    // The data is stored uncompressed after the marker: macOS writes and reads LZVN's end-of-stream
                    // op-code, as in a resource fork; 0xff is zlib's marker, and no LZVN data can start with it
                    compressed.position(1);
                    // A damaged size can be less than what is stored: keep what fits
                    compressed.limit(Math.min(compressed.capacity(), 1 + data.capacity()));
                    decoded = compressed.remaining();
                    data.put(compressed);
                } else {
                    decoded = LzvnDecode.decodeBuffer(compressed, data).getDestOffset();
                    // The decoder can copy a few bytes of the stored data past the last one it decoded
                    Arrays.fill(data.array(), decoded, data.capacity(), (byte) 0);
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
            return new AttributeLzvnCompression(file, attributeData, decmpfsDiskHeader);
        }
    }
}