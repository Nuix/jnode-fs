package org.jnode.fs.hfsplus.compression;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.jnode.fs.hfsplus.HfsPlusFile;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.util.Interruptions;

/**
 * Attribute stored 'compressed' data 'Type 1'. Type 1 is no-compression, i.e. data is just stored.
 *
 * <p>A read that fails throws, and is tried again by the next; if that fails too, it gives what could be read, and
 * zeros after it, with a warning. Data stored shorter than the header says is given the same way, without a failure
 * first. A file whose data keeps failing is read from the device again by every read: nothing is kept.</p>
 *
 * <p>An attribute longer than 128 KiB, far more than macOS writes, is cut to that. A read that starts past 1032 times
 * the stored length fails, whatever size the header gives.</p>
 *
 * @author Luke Quinane
 */
public class AttributeType1Compression implements HfsPlusCompression {

    /**
     * The attribute data to read in.
     */
    private final AttributeData attributeData;

    /**
     * The copy of the data, set once read. Each read takes its own view of it.
     */
    private volatile ByteBuffer uncompressed;

    /**
     * Whether reading the data has failed, other than by an interruption. Such a read throws the first time;
     * if the data still cannot be read the next time, that read gives what was read before the failure, and zeros after
     * it.
     */
    private volatile boolean failedBefore;

    /**
     * The size of the data as the header says, or 0 if it is not known: the size of what is stored is used then.
     */
    private final long size;

    /**
     * Logs data that reads as zeros.
     */
    private final DamagedDataLog damagedDataLog;

    /**
     * Creates a new instance, for a file and a size that are not known: damage is logged without the file's CNID, and
     * data stored shorter than the header says is not noticed.
     *
     * @param attributeData the attribute data to read from.
     */
    public AttributeType1Compression(AttributeData attributeData) {
        this(null, attributeData, 0);
    }

    private AttributeType1Compression(HfsPlusFile file, AttributeData attributeData, long size) {
        this.size = size;
        this.damagedDataLog = new DamagedDataLog(file);
        this.attributeData = attributeData;
    }

    @Override
    public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException {
        ByteBuffer data = uncompressed;
        if (data == null) {
            // 'Type1' is no compression, just copy the data out
            boolean isRetry = failedBefore;
            int storedLength = InlineData.getStoredLength(attributeData);
            data = InlineData.allocate(Math.max(size, storedLength), storedLength);
            data.limit(storedLength);
            try {
                attributeData.read(fs, DecmpfsDiskHeader.LENGTH, data);
                damagedDataLog.logIfShort(storedLength, size);
                uncompressed = data;
            } catch (IOException | RuntimeException e) {
                if (Interruptions.isInterrupted(e)) {
                    throw e;
                }
                // Not the flag as it is now: another first read may have failed while this one ran, on the same fault.
                if (!isRetry) {
                    failedBefore = true;
                    throw e;
                }
                damagedDataLog.log("the data cannot be read (" + e + ")");
            }
        }

        InlineData.read(data, Math.max(size, data.capacity()), fileOffset, dest);
    }

    /**
     * The factory for this compression type.
     */
    public static class Factory implements HfsPlusCompressionFactory {
        @Override
        public HfsPlusCompression createDecompressor(HfsPlusFile file, AttributeData attributeData,
                                                     DecmpfsDiskHeader decmpfsDiskHeader) {
            return new AttributeType1Compression(file, attributeData, decmpfsDiskHeader.getUncompressedSize());
        }
    }
}
