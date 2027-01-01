package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;
import org.jnode.util.LittleEndian;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The data of a dedup reparse point: the chunk store the file is in, and the stream maps for its ranges.
 *
 * <p>It starts with a u16 format and a u16 length. The short format (0x0201) then has fixed fields. The others (0x0102,
 * 0x0103) have a {@code FeRp} property block, which holds the {@code DdRp} block listing the ranges and may hold the
 * {@code RbRp} block of a {@link DedupRecallBitmap}. The last four bytes of every format are a CRC-32 of the rest.</p>
 */
final class DedupReparseData {

    private static final Logger log = LoggerFactory.getLogger(DedupReparseData.class);

    private static final int FORMAT_PROPERTIES = 0x0102;
    private static final int FORMAT_PROPERTIES_3 = 0x0103;
    private static final int FORMAT_SHORT = 0x0201;

    private static final int PROPERTIES_OFFSET = 4;

    private static final int SHORT_FILE_SIZE = 0x08;
    private static final int SHORT_STORE_ID = 0x18;
    private static final int SHORT_RANGE = 0x38;

    /** Properties of the FeRp block. */
    private static final int STORE_ID = 2;
    private static final int OPTIMISED_LENGTH = 4;
    private static final int BITMAP_TYPE = 6;
    private static final int RECALL_BITMAP = 7;
    private static final int RANGES = 8;

    /** Values of {@link #BITMAP_TYPE}: a recall bitmap, or none as the allocated clusters say what was recalled. */
    private static final int BITMAP_TYPE_BITMAP = 0;
    private static final int BITMAP_TYPE_ALLOCATION = 2;

    /** The first property of the DdRp block that holds ranges. It can hold several, and so can the ones after it. */
    private static final int FIRST_RANGE = 2;

    private static final int GUID_SIZE = 16;

    private final String storeId;
    private final List<DedupRange> ranges;
    private final long optimisedLength;
    private final boolean damaged;
    private DedupRecallBitmap recallBitmap;

    /**
     * Reads the reparse data.
     *
     * @param data the data after the reparse point's tag and length.
     * @param name names the file in the log.
     * @throws IOException if the format is not known, or the data is too damaged to find the file's chunks.
     */
    DedupReparseData(byte[] data, String name) throws IOException {
        if (data.length < PROPERTIES_OFFSET) {
            throw new IOException("the dedup reparse point holds only " + data.length + " bytes");
        }

        damaged = !matchesChecksum(data);
        if (damaged) {
            log.warn("The dedup reparse point of {} does not match its checksum", name);
        }

        int format = LittleEndian.getUInt16(data, 0);
        switch (format) {
            case FORMAT_SHORT:
                if (data.length < SHORT_RANGE + DedupRange.LOCATION_SIZE) {
                    throw new IOException("the dedup reparse point holds only " + data.length + " bytes");
                }
                storeId = readGuid(data, SHORT_STORE_ID);
                ranges = Collections.singletonList(
                    DedupRange.readShort(data, SHORT_RANGE, LittleEndian.getInt64(data, SHORT_FILE_SIZE)));
                optimisedLength = ranges.get(0).getEnd();
                break;

            case FORMAT_PROPERTIES:
            case FORMAT_PROPERTIES_3:
                DedupPropertyBlock file =
                    new DedupPropertyBlock(data, PROPERTIES_OFFSET, data.length - PROPERTIES_OFFSET, "FeRp");
                storeId = readGuid(data, file.getOffset(STORE_ID, GUID_SIZE));
                ranges = readRanges(data, nested(data, file, RANGES, "DdRp"), name);
                optimisedLength = Math.max(LittleEndian.getInt64(data, file.getOffset(OPTIMISED_LENGTH, 8)),
                    ranges.stream().mapToLong(DedupRange::getEnd).max().orElse(0));
                if (!damaged) {
                    readRecallBitmap(data, file, name);
                }
                break;

            default:
                throw new IOException(String.format("unsupported dedup reparse format 0x%04x", format));
        }

        if (optimisedLength <= 0) {
            throw new IOException("the dedup reparse point has an invalid file size of " + optimisedLength + " bytes");
        }
    }

    /**
     * Checks whether data is that of a dedup reparse point, of a known format and with the right checksum.
     */
    static boolean isUndamaged(byte[] data) {
        if (data.length < PROPERTIES_OFFSET) {
            return false;
        }
        int format = LittleEndian.getUInt16(data, 0);
        return (format == FORMAT_SHORT || format == FORMAT_PROPERTIES || format == FORMAT_PROPERTIES_3) && matchesChecksum(data);
    }

    private static boolean matchesChecksum(byte[] data) {
        int size = data.length - 4;
        CRC32 crc = new CRC32();
        crc.update(data, 0, size);
        return crc.getValue() == LittleEndian.getUInt32(data, size);
    }

    private static DedupPropertyBlock nested(byte[] data, DedupPropertyBlock parent, int index, String signature)
        throws IOException {
        return new DedupPropertyBlock(data, parent.getOffset(index, 1), parent.getSize(index), signature);
    }

    /**
     * Reads the ranges that can be read. The parts of the file in any others then have no range, so they fail to read.
     */
    private static List<DedupRange> readRanges(byte[] data, DedupPropertyBlock block, String name) {
        List<DedupRange> ranges = new ArrayList<>();
        // Properties can share their bytes in crafted data, so the number of ranges is limited too
        int limit = data.length / DedupRange.SIZE;
        for (int i = FIRST_RANGE; i < block.getCount() && ranges.size() < limit; i++) {
            if (block.getSize(i) == 0) {
                continue;
            }
            int offset;
            try {
                offset = block.getOffset(i, DedupRange.SIZE);
            } catch (IOException e) {
                log.warn("Ignoring ranges of deduplicated {}: {}", name, e.getMessage());
                continue;
            }
            for (int j = 0; j < block.getSize(i) / DedupRange.SIZE; j++) {
                DedupRange range = DedupRange.read(data, offset + j * DedupRange.SIZE);
                if (range.getStart() >= 0 && range.getEnd() > range.getStart()) {
                    ranges.add(range);
                } else {
                    log.warn("Ignoring a damaged {} of deduplicated {}", range, name);
                }
            }
        }
        return Collections.unmodifiableList(ranges);
    }

    /**
     * Reads the recall bitmap, if the file uses one. Most of a file can be read without it, so one that cannot be read is
     * taken as none.
     */
    private void readRecallBitmap(byte[] data, DedupPropertyBlock file, String name) {
        try {
            long bitmapType = LittleEndian.getUInt32(data, file.getOffset(BITMAP_TYPE, 4));
            if (bitmapType == BITMAP_TYPE_BITMAP) {
                recallBitmap = new DedupRecallBitmap(nested(data, file, RECALL_BITMAP, "RbRp"), data);
            } else if (bitmapType != BITMAP_TYPE_ALLOCATION) {
                throw new IOException("unsupported dedup recall bitmap type " + bitmapType);
            }
        } catch (IOException e) {
            log.warn("Cannot tell which parts of deduplicated {} were written since: {}", name, e.getMessage());
        }
    }

    /**
     * Formats a GUID as Windows does in the name of the chunk store's directory.
     */
    private static String readGuid(byte[] data, int offset) {
        StringBuilder guid = new StringBuilder(String.format("{%08X-%04X-%04X-", LittleEndian.getUInt32(data, offset),
            LittleEndian.getUInt16(data, offset + 4), LittleEndian.getUInt16(data, offset + 6)));
        for (int i = 8; i < GUID_SIZE; i++) {
            guid.append(i == 10 ? "-" : "").append(String.format("%02X", data[offset + i]));
        }
        return guid.append('}').toString();
    }

    /**
     * Gets the GUID of the chunk store, in braces.
     */
    String getStoreId() {
        return storeId;
    }

    /**
     * Gets the ranges of the file that are in the chunk store.
     */
    List<DedupRange> getRanges() {
        return ranges;
    }

    /**
     * Gets which blocks the file's own data attribute holds, or {@code null} if the reparse point does not say or that part
     * cannot be read. The attribute's allocated clusters are then the only sign.
     */
    DedupRecallBitmap getRecallBitmap() {
        return recallBitmap;
    }

    /**
     * Checks whether the data does not match its checksum, so that any of it may be wrong. The recall bitmap is then not used.
     */
    boolean isDamaged() {
        return damaged;
    }

    /**
     * Gets the size of the file when it was optimised. The chunk store has the file up to there, whatever the ranges say.
     */
    long getOptimisedLength() {
        return optimisedLength;
    }
}
