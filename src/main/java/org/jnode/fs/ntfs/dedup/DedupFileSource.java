package org.jnode.fs.ntfs.dedup;

import java.io.IOException;

/**
 * Reads the raw bytes of a file: a chunk store container, or the data attribute of a deduplicated file.
 */
interface DedupFileSource {

    long getLength();

    void read(long offset, byte[] dest, int destOffset, int length) throws IOException;
}
