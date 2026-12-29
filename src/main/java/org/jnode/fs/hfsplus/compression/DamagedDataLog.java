package org.jnode.fs.hfsplus.compression;

import java.util.concurrent.atomic.AtomicBoolean;
import org.jnode.fs.hfsplus.HfsPlusFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logs that a decompressor gives zeros in place of data it could not read or decode: as a warning the first time, at
 * debug level after that, as a file is read many times.
 */
final class DamagedDataLog {

    private static final Logger log = LoggerFactory.getLogger(DamagedDataLog.class);

    private final HfsPlusFile file;
    private final AtomicBoolean warned = new AtomicBoolean();

    /**
     * @param file the compressed file, or {@code null} if not known.
     */
    DamagedDataLog(HfsPlusFile file) {
        this.file = file;
    }

    /**
     * Logs what was found.
     *
     * @param what the damage, in words.
     */
    void log(String what) {
        String message = "Damaged compressed file, CNID " +
            (file == null ? "unknown" : file.getCatalogFile().getFileId().getId()) + ": " + what +
            "; what is missing reads as zeros (logged once per open file, at debug level after that)";
        if (warned.compareAndSet(false, true)) {
            log.warn(message);
        } else {
            log.debug(message);
        }
    }

    /**
     * Logs data that decoded to less than its size, if it did.
     *
     * @param decoded the number of bytes decoded.
     * @param size the number of bytes there should be.
     */
    void logIfShort(int decoded, long size) {
        if (decoded < size) {
            log(decoded + " of " + size + " bytes decoded");
        }
    }

    /**
     * Logs a read from a chunk that decoded to less than what is read from it, if it did.
     *
     * @param chunk the number of the chunk.
     * @param decoded the number of bytes decoded.
     * @param endInChunk where the read ends in the chunk; the end of the file is taken instead if it is before.
     * @param leftInFile the number of bytes from the start of the chunk to the end of the file.
     */
    void logIfChunkShort(int chunk, int decoded, int endInChunk, long leftInFile) {
        if (decoded < Math.min(endInChunk, leftInFile)) {
            log("chunk " + chunk + " decoded to " + decoded + " bytes only");
        }
    }
}
