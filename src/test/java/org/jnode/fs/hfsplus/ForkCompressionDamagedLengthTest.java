/*
 * $Id$
 *
 * Copyright (C) 2003-2014 JNode.org
 *
 * This library is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published
 * by the Free Software Foundation; either version 2.1 of the License, or
 * (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this library; If not, write to the Free Software Foundation, Inc.,
 * 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 */
package org.jnode.fs.hfsplus;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.compression.HfsPlusCompression;
import org.jnode.fs.hfsplus.compression.LzvnForkCompression;
import org.jnode.fs.hfsplus.compression.ZlibForkCompression;
import org.jnode.fs.service.FileSystemService;
import org.jnode.util.LittleEndian;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;

/**
 * A damaged length in a resource fork (of a chunk, or of the table of chunks) is not allocated in full: a read asks the
 * fork for two chunks at most. A length past the end of the fork still fails the read.
 */
public class ForkCompressionDamagedLengthTest
{
    private static final int CHUNK = 0x10000;
    private static final int DAMAGED = 0x7ffffff0;

    private final byte[] content = new byte[CHUNK];

    private File testFile;
    private FileDevice device;
    private HfsPlusEntry entry;

    @Before
    public void setUp() throws Exception
    {
        Arrays.fill(content, (byte) 'a');
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = FileSystemTestUtils.getTestFile("org/jnode/fs/hfsplus/compressed.dd");
        device = new FileDevice(testFile, "r");
        HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
        entry = (HfsPlusEntry) fs.getRootEntry().getDirectory().getEntry("zlib.txt");
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testLongChunkInsideTheFork() throws Exception
    {
        byte[] tooLong = Arrays.copyOf(content, 50 * CHUNK);
        assertReadsAChunk(new CompressedForks.Fork(CompressedForks.zlibFork(tooLong)), true);
        assertReadsAChunk(new CompressedForks.Fork(CompressedForks.lzvnFork(tooLong)), false);
    }

    @Test
    public void testChunkPastTheEndOfTheFork()
    {
        byte[] zlib = CompressedForks.zlibFork(content);
        LittleEndian.setInt32(zlib, 0x10c, DAMAGED);
        assertFails(zlib, true);

        byte[] lzvn = CompressedForks.lzvnFork(content);
        LittleEndian.setInt32(lzvn, 4, DAMAGED);
        assertFails(lzvn, false);
    }

    @Test
    public void testChunkThatEndsBeforeItStarts()
    {
        // As an int, the length would be about 1.5 GiB
        byte[] lzvn = CompressedForks.lzvnFork(content, content);
        LittleEndian.setInt32(lzvn, 4, 0xa0000000);
        CompressedForks.Fork fork = new CompressedForks.Fork(lzvn);

        IOException failure = assertThrows(IOException.class,
            () -> compression(fork, false).read(null, CHUNK, ByteBuffer.allocate(CHUNK)));

        assertThat(failure.getMessage(), containsString("damaged length: -"));
        assertThat(fork.longestRead(), lessThanOrEqualTo(2 * CHUNK));
    }

    @Test
    public void testTableOfChunksPastTheEndOfTheFork()
    {
        byte[] zlib = CompressedForks.zlibFork(content);
        LittleEndian.setInt32(zlib, 0x104, DAMAGED / 8);
        assertFails(zlib, true);

        byte[] lzvn = CompressedForks.lzvnFork(content);
        LittleEndian.setInt32(lzvn, 0, DAMAGED);
        assertFails(lzvn, false);
    }

    private void assertReadsAChunk(CompressedForks.Fork fork, boolean zlib) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate(CHUNK);
        compression(fork, zlib).read(null, 0, buffer);

        assertArrayEquals(content, buffer.array());
        assertThat(fork.longestRead(), lessThanOrEqualTo(2 * CHUNK));
    }

    private void assertFails(byte[] damaged, boolean zlib)
    {
        CompressedForks.Fork fork = new CompressedForks.Fork(damaged);

        assertThrows(EOFException.class, () -> compression(fork, zlib).read(null, 0, ByteBuffer.allocate(CHUNK)));
        assertThat(fork.longestRead(), lessThanOrEqualTo(2 * CHUNK));
    }

    private HfsPlusCompression compression(CompressedForks.Fork fork, boolean zlib)
    {
        HfsPlusFile file = CompressedForks.file(entry, fork);
        return zlib ? new ZlibForkCompression(file) : new LzvnForkCompression(file);
    }
}
