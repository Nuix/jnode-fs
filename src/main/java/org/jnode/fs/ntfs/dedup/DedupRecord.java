package org.jnode.fs.ntfs.dedup;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.jnode.util.LittleEndian;

/**
 * The header of a {@code Ckhr} record in a chunk store container. The payload follows it.
 *
 * <pre>
 * 0x00  "Ckhr"
 * 0x08  u32  record ID
 * 0x0c  u32  payload size
 * 0x10  u16  type
 * 0x12  u16  header size after the first 0x30 bytes
 * 0x20  u32  compression format         (chunks only)
 * 0x28       hash of the chunk's data   (chunks only)
 * </pre>
 */
final class DedupRecord {

    /**
     * The number of bytes {@link #read} needs.
     */
    static final int FIXED_SIZE = 0x30;

    static final int TYPE_CHUNK = 1;
    static final int TYPE_STREAM_MAP = 2;

    private final long id;
    private final long payloadSize;
    private final int type;
    private final int headerSize;
    private final long compression;

    private DedupRecord(byte[] header) {
        id = LittleEndian.getUInt32(header, 0x08);
        payloadSize = LittleEndian.getUInt32(header, 0x0c);
        type = LittleEndian.getUInt16(header, 0x10);
        headerSize = FIXED_SIZE + LittleEndian.getUInt16(header, 0x12);
        compression = LittleEndian.getUInt32(header, 0x20);
    }

    /**
     * Reads a record header.
     *
     * @param header the first {@link #FIXED_SIZE} bytes.
     * @return the header, or {@code null} if there is no record there.
     */
    static DedupRecord read(byte[] header) {
        return hasSignature(header, 0, "Ckhr") ? new DedupRecord(header) : null;
    }

    /**
     * Checks for one of the four character signatures of the dedup structures.
     */
    static boolean hasSignature(byte[] data, int offset, String signature) {
        return offset + 4 <= data.length && Arrays.equals(Arrays.copyOfRange(data, offset, offset + 4),
            signature.getBytes(StandardCharsets.US_ASCII));
    }

    long getId() {
        return id;
    }

    long getPayloadSize() {
        return payloadSize;
    }

    int getType() {
        return type;
    }

    /**
     * Gets the full size of the header, which is where the payload starts.
     */
    int getHeaderSize() {
        return headerSize;
    }

    long getCompression() {
        return compression;
    }
}
