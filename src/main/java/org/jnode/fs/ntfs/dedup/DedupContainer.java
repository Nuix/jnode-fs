package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.jnode.fs.util.Interruptions;
import org.jnode.util.LittleEndian;

/**
 * A container file of the chunk store ({@code *.ccc}): a header, a redirection table, then records.
 *
 * <p>Garbage collection moves records within a container but does not update what refers to them. The redirection table
 * ({@code Rrtl}, at 0x3000 with a backup at 0x4000) says where they went:</p>
 *
 * <pre>
 * 0x08  u32  item count
 * 0x0c  u32  item size (8)
 * 0x20       {u32 record ID, u32 offset} for each item
 * </pre>
 */
final class DedupContainer {

    private static final int[] TABLE_OFFSETS = {0x3000, 0x4000};
    private static final int TABLE_SIZE = 0x1000;
    private static final int TABLE_HEADER_SIZE = 0x20;
    private static final int TABLE_ITEM_SIZE = 8;
    private static final int TABLE_ITEMS = (TABLE_SIZE - TABLE_HEADER_SIZE) / TABLE_ITEM_SIZE;

    private final String name;
    private final DedupFileSource source;
    private Map<Long, Long> redirections;
    private volatile boolean redirectionsMissing;

    DedupContainer(String name, DedupFileSource source) {
        this.name = name;
        this.source = source;
    }

    /**
     * Reads a record.
     */
    interface PayloadReader<T> {
        T read(DedupRecord record, byte[] payload) throws IOException;
    }

    /**
     * Finds a record and reads its payload.
     *
     * @param location   where the record was when it was referred to.
     * @param type       the record's type.
     * @param maxPayload the largest payload to accept, so that a damaged size cannot exhaust the memory.
     * @param reader     turns the payload into the result.
     * @throws IOException if the record is not there or cannot be read.
     */
    <T> T read(DedupRecordLocation location, int type, int maxPayload, PayloadReader<T> reader) throws IOException {
        long offset = location.getOffset();
        DedupRecord record = readHeader(offset, location.getRecordId(), type);
        if (record == null) {
            Long moved = getRedirections().get(location.getRecordId());
            if (moved != null) {
                offset = moved;
                record = readHeader(offset, location.getRecordId(), type);
            }
        }
        if (record == null) {
            throw new IOException("record " + location + " is not in " + name + (redirectionsMissing ?
                ", which has more moved records than the " + TABLE_ITEMS + " that can be read" : ""));
        }

        long payloadStart = offset + record.getHeaderSize();
        if (record.getPayloadSize() > Math.min(maxPayload, source.getLength() - payloadStart)) {
            throw new IOException("record " + location + " in " + name + " has an invalid size of " +
                record.getPayloadSize() + " bytes");
        }

        byte[] payload = new byte[(int) record.getPayloadSize()];
        source.read(payloadStart, payload, 0, payload.length);
        return reader.read(record, payload);
    }

    /**
     * Reads the record header at an offset, or returns {@code null} if the wanted record is not there.
     */
    private DedupRecord readHeader(long offset, long recordId, int type) throws IOException {
        if (offset + DedupRecord.FIXED_SIZE > source.getLength()) {
            return null;
        }
        byte[] header = new byte[DedupRecord.FIXED_SIZE];
        source.read(offset, header, 0, header.length);
        DedupRecord record = DedupRecord.read(header);
        return record != null && record.getId() == recordId && record.getType() == type ? record : null;
    }

    private synchronized Map<Long, Long> getRedirections() throws IOException {
        if (redirections == null) {
            Map<Long, Long> found = new HashMap<>();
            IOException failure = null;
            for (int tableOffset : TABLE_OFFSETS) {
                try {
                    readRedirections(tableOffset, found);
                } catch (IOException e) {
                    if (Interruptions.isInterruption(e)) {
                        throw e;
                    }
                    failure = e;
                }
            }
            if (found.isEmpty() && failure != null) {
                throw failure;
            }
            redirections = found;
        }
        return redirections;
    }

    private void readRedirections(int tableOffset, Map<Long, Long> found) throws IOException {
        if (tableOffset + TABLE_SIZE > source.getLength()) {
            return;
        }

        byte[] table = new byte[TABLE_SIZE];
        source.read(tableOffset, table, 0, table.length);
        if (!DedupRecord.hasSignature(table, 0, "Rrtl") || LittleEndian.getUInt32(table, 0xc) != TABLE_ITEM_SIZE) {
            return;
        }

        long count = LittleEndian.getUInt32(table, 8);
        redirectionsMissing |= count > TABLE_ITEMS;
        for (int i = TABLE_HEADER_SIZE; i < TABLE_SIZE && count > 0; i += TABLE_ITEM_SIZE, count--) {
            found.putIfAbsent(LittleEndian.getUInt32(table, i), LittleEndian.getUInt32(table, i + 4));
        }
    }
}
