package org.jnode.fs.hfsplus.compression;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.jnode.fs.hfsplus.HfsPlusFile;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LZVN compressed data stored off in the file's resource fork.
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
     * Creates a new decompressor.
     *
     * @param file the file to read from.
     */
    public LzvnForkCompression(HfsPlusFile file) {
        this.file = file;
    }

    @Override
    public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException {
        if (lzvnForkCompressionDetails == null) {
            lzvnForkCompressionDetails = new LzvnForkCompressionDetails(fs, file.getCatalogFile().getResources());
        }

        while (dest.remaining() > 0) {
            int chunk = (int) (fileOffset / LZVN_FORK_CHUNK_SIZE);
            long chunkOffset = lzvnForkCompressionDetails.getChunkOffset(chunk);
            long nextChunkOffset = lzvnForkCompressionDetails.getChunkOffset(chunk + 1);
            long chunkLength = nextChunkOffset - chunkOffset;

            // Read in the compressed chunk
            ByteBuffer compressed = ByteBuffer.allocate((int) chunkLength);
            file.getCatalogFile().getResources().read(fs, chunkOffset, compressed);

            // Decompress the chunk
            ByteBuffer uncompressed = ByteBuffer.allocate(LZVN_FORK_WORKSPACE_SIZE);

            // A chunk that starts with an end-of-stream op-code is just stored uncompressed after it. The decoder is
            // not asked: it takes the op-code as 8 bytes long, and fails on a last chunk of a few bytes
            if (compressed.get(0) == LZVN_END_OF_STREAM ||
                LzvnDecode.decodeBuffer(compressed, uncompressed).getDestOffset() == 0) {
                log.debug("Uncompressed chunk at offset: " + fileOffset);
                compressed.position(1); // Skip the end-of-stream op-code
                // A damaged length can be more than a chunk: keep what fits
                compressed.limit((int) Math.min(chunkLength, 1 + LZVN_FORK_CHUNK_SIZE));
                uncompressed.put(compressed);
            }

            // Copy the data into the destination buffer. A chunk that decodes short (damaged) is zeros up to its end,
            // apart from a few bytes the decoder can copy past the last one it decoded
            int positionInChunk = (int) (fileOffset % LZVN_FORK_CHUNK_SIZE);
            int copySize = Math.min(dest.remaining(), LZVN_FORK_CHUNK_SIZE - positionInChunk);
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
            return new LzvnForkCompression(file);
        }
    }
}