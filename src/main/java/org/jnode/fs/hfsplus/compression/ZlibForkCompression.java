package org.jnode.fs.hfsplus.compression;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import org.jnode.fs.hfsplus.HfsPlusFile;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.util.FSUtils;

/**
 * ZLIB compressed data stored off in the file's resource fork.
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
public class ZlibForkCompression implements HfsPlusCompression {

    /**
     * The zlib fork compression chunk size.
     */
    private static final int ZLIB_FORK_CHUNK_SIZE = 0x10000;

    /**
     * The HFS+ file.
     */
    private final HfsPlusFile file;

    /**
     * The detail of the fork compression if it is being used.
     */
    private volatile ZlibForkCompressionDetails zlibForkCompressionDetails;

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
    public ZlibForkCompression(HfsPlusFile file) {
        this(file, Long.MAX_VALUE);
    }

    /**
     * Creates a new decompressor.
     *
     * @param file the file to read from.
     * @param uncompressedSize the size of the file's data, once decompressed.
     */
    public ZlibForkCompression(HfsPlusFile file, long uncompressedSize) {
        this.file = file;
        this.uncompressedSize = uncompressedSize;
        this.damagedDataLog = new DamagedDataLog(file);
    }

    @Override
    public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException {
        if (zlibForkCompressionDetails == null) {
            zlibForkCompressionDetails = new ZlibForkCompressionDetails(fs, file.getCatalogFile().getResources());
        }

        while (dest.remaining() > 0) {
            int chunk = FSUtils.checkedCast(fileOffset / ZLIB_FORK_CHUNK_SIZE);
            int chunkLength = zlibForkCompressionDetails.getChunkLength(chunk);
            long chunkOffset = zlibForkCompressionDetails.getChunkOffset(chunk);
            ByteBuffer compressed = ForkReads.readChunk(fs, file.getCatalogFile().getResources(), chunkOffset,
                chunkLength, 2 * ZLIB_FORK_CHUNK_SIZE);

            ByteBuffer uncompressed = ByteBuffer.allocate(ZLIB_FORK_CHUNK_SIZE);
            int decoded;

            if (compressed.array()[0] == (byte) 0xff) {
                // 0xff seems to be a marker for uncompressed data. Skip this byte any just copy the data out.
                compressed.position(1);
                // A damaged length can be more than a chunk: keep what fits
                compressed.limit(Math.min(compressed.capacity(), 1 + ZLIB_FORK_CHUNK_SIZE));
                decoded = compressed.remaining();
                uncompressed.put(compressed);
            } else {
                Inflater inflater = new Inflater();
                inflater.setInput(compressed.array());

                try {
                    decoded = inflater.inflate(uncompressed.array());
                } catch (DataFormatException e) {
                    throw new IllegalStateException("Error uncompressing data", e);
                } finally {
                    inflater.end();
                }
            }

            // A chunk that decodes short (damaged) leaves zeros up to the end of the chunk
            int positionInChunk = (int) (fileOffset % ZLIB_FORK_CHUNK_SIZE);
            int copySize = Math.min(dest.remaining(), ZLIB_FORK_CHUNK_SIZE - positionInChunk);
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
            return new ZlibForkCompression(file, decmpfsDiskHeader.getUncompressedSize());
        }
    }
}
