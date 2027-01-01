package org.jnode.fs.hfsplus.compression;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.jnode.fs.hfsplus.HfsPlusFile;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.util.FSUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LZVN compressed data stored off in the file's resource fork.
 *
 * <p>A stored chunk longer than two chunks is damaged, and is cut to that if the fork reaches its end; if not, reading
 * it fails. A chunk that decodes to less than it should reads as zeros after that, with a warning. The
 * chunk table is allocated at the length the fork gives for it, if the fork is that long, and then kept as a list of
 * numbers several times that size.</p>
 *
 * <p>A chunk whose decoding fails, even part way, or that has no data, fails each read of it, and with it the good
 * chunks of the same read; a read of those chunks alone gives them. What decoded before the failure is not given.</p>
 *
 * @author Luke Quinane
 */
public class LzvnForkCompression implements HfsPlusCompression {

    /**
     * The logger for this class.
     */
    private static final Logger log = LoggerFactory.getLogger(LzvnForkCompression.class);

    /**
     * The LZVN fork compression chunk size.
     */
    private static final int LZVN_FORK_CHUNK_SIZE = 0x10000;

    /**
     * The LZVN end-of-stream op-code.
     */
    private static final byte LZVN_END_OF_STREAM = 0x06;

    /**
     * The LZVN fork compression chunk workspace size.
     */
    private static final int LZVN_FORK_WORKSPACE_SIZE = 0x80000;

    /**
     * The HFS+ file.
     */
    private final HfsPlusFile file;

    /**
     * The detail of the fork compression if it is being used.
     */
    private volatile LzvnForkCompressionDetails lzvnForkCompressionDetails;

    /**
     * The size of the file's data, once decompressed.
     */
    private final long uncompressedSize;

    /**
     * Logs a chunk that decodes to less than what is read from it.
     */
    private final DamagedDataLog damagedDataLog;

    /**
     * Creates a new decompressor for a file whose size is not known: a read past its end is logged as damage.
     *
     * @param file the file to read from.
     */
    public LzvnForkCompression(HfsPlusFile file) {
        this(file, Long.MAX_VALUE);
    }

    /**
     * Creates a new decompressor.
     *
     * @param file the file to read from.
     * @param uncompressedSize the size of the file's data, once decompressed.
     */
    public LzvnForkCompression(HfsPlusFile file, long uncompressedSize) {
        this.file = file;
        this.uncompressedSize = uncompressedSize;
        this.damagedDataLog = new DamagedDataLog(file);
    }

    @Override
    public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException {
        if (lzvnForkCompressionDetails == null) {
            lzvnForkCompressionDetails = new LzvnForkCompressionDetails(fs, file.getCatalogFile().getResources());
        }

        while (dest.remaining() > 0) {
            int chunk = FSUtils.checkedCast(fileOffset / LZVN_FORK_CHUNK_SIZE);
            long chunkOffset = lzvnForkCompressionDetails.getChunkOffset(chunk);
            long nextChunkOffset = lzvnForkCompressionDetails.getChunkOffset(chunk + 1);
            long chunkLength = nextChunkOffset - chunkOffset;

            // Read in the compressed chunk
            ByteBuffer compressed = ForkReads.readChunk(fs, file.getCatalogFile().getResources(), chunkOffset,
                chunkLength, 2 * LZVN_FORK_CHUNK_SIZE);

            // Decompress the chunk
            ByteBuffer uncompressed = ByteBuffer.allocate(LZVN_FORK_WORKSPACE_SIZE);

            // A chunk that starts with an end-of-stream op-code is just stored uncompressed after it. The decoder is
            // not asked: it takes the op-code as 8 bytes long, and fails on a last chunk of a few bytes. One that the
            // decoder gets nothing from is taken as stored too
            int decoded = compressed.get(0) == LZVN_END_OF_STREAM ?
                0 : LzvnDecode.decodeBuffer(compressed, uncompressed).getDestOffset();
            if (decoded == 0) {
                log.debug("Uncompressed chunk at offset: " + fileOffset);
                compressed.position(1); // Skip the end-of-stream op-code
                // A damaged length can be more than a chunk: keep what fits
                compressed.limit(Math.min(compressed.capacity(), 1 + LZVN_FORK_CHUNK_SIZE));
                decoded = compressed.remaining();
                uncompressed.put(compressed);
            }

            // Copy the data into the destination buffer. A chunk that decodes short (damaged) is zeros up to its end:
            // the decoder can copy a few bytes of the stored data past the last one it decoded
            if (decoded < LZVN_FORK_CHUNK_SIZE) {
                Arrays.fill(uncompressed.array(), decoded, LZVN_FORK_CHUNK_SIZE, (byte) 0);
            }
            int positionInChunk = (int) (fileOffset % LZVN_FORK_CHUNK_SIZE);
            int copySize = Math.min(dest.remaining(), LZVN_FORK_CHUNK_SIZE - positionInChunk);
            damagedDataLog.logIfChunkShort(chunk, decoded, positionInChunk + copySize,
                uncompressedSize - (fileOffset - positionInChunk));
            uncompressed.limit(positionInChunk + copySize);
            uncompressed.position(positionInChunk);
            dest.put(uncompressed);

            fileOffset += copySize;
        }
    }

    /**
     * The factory for this compression type.
     */
    public static class Factory implements HfsPlusCompressionFactory {
        @Override
        public HfsPlusCompression createDecompressor(HfsPlusFile file, AttributeData attributeData,
                                                     DecmpfsDiskHeader decmpfsDiskHeader) {
            return new LzvnForkCompression(file, decmpfsDiskHeader.getUncompressedSize());
        }
    }
}