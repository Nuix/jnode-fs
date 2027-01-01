package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import org.jnode.fs.util.Interruptions;

/**
 * A chunk store of a volume. Every deduplicated file of the volume reads through it.
 *
 * <p>It keeps the last few chunks and stream maps for all the files together, so an open file holds no data itself and
 * the memory in use does not grow with the number of files.</p>
 */
final class DedupChunkStore {

    /**
     * The data of a chunk. It is shared, so must not be changed.
     */
    static final class Chunk {
        private final byte[] data;
        private final boolean damaged;

        Chunk(byte[] data, boolean damaged) {
            this.data = data;
            this.damaged = damaged;
        }

        byte[] getData() {
            return data;
        }

        /**
         * Checks whether the data does not match its hash.
         */
        boolean isDamaged() {
            return damaged;
        }
    }

    private static final int COMPRESSION_NONE = 0;
    private static final int COMPRESSION_XPRESS = 2;

    /**
     * The largest chunk to accept. Windows makes them up to 128 KiB.
     */
    static final int MAX_CHUNK_SIZE = 1 << 20;

    /**
     * The largest stream map to accept, enough for a million chunks. A map usually covers about 1 GiB, some 20,000.
     */
    private static final int MAX_STREAM_MAP_SIZE = 64 << 20;

    /** How much of each to keep: some 60 chunks, and the maps of some 50 ranges of 1 GiB. */
    private static final int CHUNK_CACHE_SIZE = 4 << 20;
    private static final int STREAM_MAP_CACHE_SIZE = 64 << 20;

    private final DedupContainers streamContainers;
    private final List<DedupContainers> chunkContainers;
    private final DedupCache<List<Object>, Chunk> chunks = new DedupCache<>(CHUNK_CACHE_SIZE);
    private final DedupCache<List<Object>, DedupStreamMap> streamMaps = new DedupCache<>(STREAM_MAP_CACHE_SIZE);

    /**
     * Creates a chunk store.
     *
     * @param directories gives the containers in the directory of a name.
     */
    DedupChunkStore(Function<String, DedupContainers> directories) {
        this.streamContainers = directories.apply("Stream");
        this.chunkContainers = Arrays.asList(directories.apply("Data"), directories.apply("Hotspot"));
    }

    /**
     * Gets the stream map of a range.
     */
    DedupStreamMap getStreamMap(DedupRange range) throws IOException {
        DedupRecordLocation location = range.getStreamMap();
        List<Object> key = Arrays.asList(location, range.getStart(), range.getEnd());
        DedupStreamMap map = streamMaps.get(key);
        if (map == null) {
            DedupContainer container = streamContainers.find(location);
            if (container == null) {
                throw missing(location);
            }
            map = container.read(location, DedupRecord.TYPE_STREAM_MAP, MAX_STREAM_MAP_SIZE,
                (record, payload) -> new DedupStreamMap(payload, range.getStart()));
            if (!map.isForRangeTo(range.getEnd())) {
                throw new IOException("stream map " + location + " is not that of " + range);
            }
            streamMaps.put(key, map, map.getSize());
        }
        return map;
    }

    /**
     * Gets a chunk.
     *
     * @param map   the stream map listing the chunk.
     * @param index the chunk's index in the map.
     */
    Chunk getChunk(DedupStreamMap map, int index) throws IOException {
        long size = map.getEnd(index) - map.getStart(index);
        if (size <= 0 || size > MAX_CHUNK_SIZE) {
            throw new IOException("chunk " + map.getChunk(index) + " has an invalid size of " + size + " bytes");
        }

        // With the hash, as another map may have the wrong one for the same chunk
        List<Object> key = Arrays.asList(map.getChunk(index), map.getHash(index), size);
        Chunk chunk = chunks.get(key);
        if (chunk == null) {
            chunk = readChunk(map.getChunk(index), map.getHash(index), (int) size);
            chunks.put(key, chunk, chunk.getData().length);
        }
        return chunk;
    }

    /**
     * Reads a chunk from the first directory that has it undamaged. If none has, a damaged one is better than none.
     */
    private Chunk readChunk(DedupRecordLocation location, ByteBuffer hash, int size) throws IOException {
        Chunk damaged = null;
        IOException failure = null;
        for (DedupContainers directory : chunkContainers) {
            try {
                DedupContainer container = directory.find(location);
                if (container != null) {
                    byte[] data = container.read(location, DedupRecord.TYPE_CHUNK, MAX_CHUNK_SIZE,
                        (record, payload) -> decompress(location, record, payload, size));
                    if (hash.equals(ByteBuffer.wrap(sha512(data), 0, hash.remaining()))) {
                        return new Chunk(data, false);
                    }
                    damaged = damaged == null ? new Chunk(data, true) : damaged;
                }
            } catch (IOException e) {
                if (Interruptions.isInterruption(e)) {
                    // The chunk that was not read may be the undamaged one
                    throw e;
                }
                failure = failure == null ? e : failure;
            }
        }
        if (damaged != null) {
            return damaged;
        }
        throw failure != null ? failure : missing(location);
    }

    private static IOException missing(DedupRecordLocation location) {
        return new IOException("the container of record " + location + " is missing");
    }

    private static byte[] decompress(DedupRecordLocation location, DedupRecord record, byte[] payload, int size)
        throws IOException {
        if (record.getCompression() == COMPRESSION_NONE) {
            if (payload.length != size) {
                throw new IOException("chunk " + location + " holds " + payload.length + " bytes, not " + size);
            }
            return payload;
        }
        if (record.getCompression() != COMPRESSION_XPRESS) {
            throw new IOException("chunk " + location + " has unsupported compression format " + record.getCompression());
        }

        byte[] chunk = new byte[size];
        try {
            XpressDecompressor.decompress(payload, chunk);
        } catch (IOException e) {
            throw new IOException("chunk " + location + " cannot be decompressed: " + e.getMessage(), e);
        }
        return chunk;
    }

    private static byte[] sha512(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-512").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java platform has SHA-512", e);
        }
    }
}
