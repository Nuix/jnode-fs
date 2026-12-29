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

import java.io.File;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.compression.HfsPlusCompression;
import org.jnode.fs.hfsplus.compression.LzvnForkCompression;
import org.jnode.fs.hfsplus.compression.ZlibForkCompression;
import org.jnode.fs.service.FileSystemService;
import org.jnode.util.LittleEndian;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;

/**
 * Files compressed in their resource fork, on hand-built forks: a file of more than 2 GiB, too large for a test image,
 * and a damaged chunk that holds less than it should. Each fork's chunks are stored uncompressed.
 */
public class ForkCompressionChunkTest
{
    private static final int CHUNK = 0x10000;
    private static final byte ZLIB_STORED = (byte) 0xff;
    private static final byte LZVN_STORED = 0x06;

    private final byte[] content = new byte[CHUNK];

    private File testFile;
    private FileDevice device;
    private HfsPlusEntry entry;

    @Before
    public void setUp() throws Exception
    {
        for (int i = 0; i < content.length; i++)
        {
            content[i] = (byte) (1 + i % 251);
        }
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
    public void testZlibPast2GiB() throws Exception
    {
        assertReadsPast2GiB(new ZlibForkCompression(file(zlibFork(pastTwoGiB()))));
    }

    @Test
    public void testLzvnPast2GiB() throws Exception
    {
        assertReadsPast2GiB(new LzvnForkCompression(file(lzvnFork(pastTwoGiB()))));
    }

    @Test
    public void testZlibShortChunkIsZerosToItsEnd() throws Exception
    {
        assertShortChunkIsZerosToItsEnd(new ZlibForkCompression(file(zlibFork(Arrays.copyOf(content, 10), content))));
    }

    @Test
    public void testLzvnShortChunkIsZerosToItsEnd() throws Exception
    {
        assertShortChunkIsZerosToItsEnd(new LzvnForkCompression(file(lzvnFork(Arrays.copyOf(content, 10), content))));
    }

    @Test
    public void testStoredChunkLongerThanAChunkReadsUpToAChunk() throws Exception
    {
        byte[] tooLong = Arrays.copyOf(content, 10 * CHUNK);
        byte[] expected = Arrays.copyOf(content, 2 * CHUNK);
        System.arraycopy(content, 0, expected, CHUNK, CHUNK);

        assertArrayEquals(expected, read(new ZlibForkCompression(file(zlibFork(tooLong, content))), 0, expected.length));
        assertArrayEquals(expected, read(new LzvnForkCompression(file(lzvnFork(tooLong, content))), 0, expected.length));
    }

    private void assertReadsPast2GiB(HfsPlusCompression compression) throws Exception
    {
        assertArrayEquals(Arrays.copyOfRange(content, 100, 300), read(compression, (1L << 31) + 100, 200));
    }

    private void assertShortChunkIsZerosToItsEnd(HfsPlusCompression compression) throws Exception
    {
        byte[] expected = Arrays.copyOf(content, 2 * CHUNK);
        Arrays.fill(expected, 10, CHUNK, (byte) 0);
        System.arraycopy(content, 0, expected, CHUNK, CHUNK);

        assertArrayEquals(expected, read(compression, 0, expected.length));
        assertArrayEquals(Arrays.copyOfRange(expected, 5, CHUNK + 5), read(compression, 5, CHUNK));
    }

    /**
     * The chunks of a file whose last chunk starts at 2 GiB; the ones before it are empty and must not be read.
     */
    private byte[][] pastTwoGiB()
    {
        byte[][] chunks = new byte[(int) ((1L << 31) / CHUNK) + 1][];
        chunks[chunks.length - 1] = content;
        return chunks;
    }

    private static byte[] zlibFork(byte[]... chunks)
    {
        // The number of chunks is at 0x104, then each chunk's offset from there and its length.
        byte[] fork = new byte[0x108 + 8 * chunks.length + storedLength(chunks)];
        LittleEndian.setInt32(fork, 0x104, chunks.length);
        int offset = 0x108 + 8 * chunks.length;
        for (int i = 0; i < chunks.length; i++)
        {
            int next = store(fork, offset, ZLIB_STORED, chunks[i]);
            LittleEndian.setInt32(fork, 0x108 + 8 * i, offset - 0x104);
            LittleEndian.setInt32(fork, 0x10c + 8 * i, next - offset);
            offset = next;
        }
        return fork;
    }

    private static byte[] lzvnFork(byte[]... chunks)
    {
        // Each chunk's offset, then the end of the last one. The first is also the length of this table.
        int offset = 4 * (chunks.length + 1);
        byte[] fork = new byte[offset + storedLength(chunks)];
        for (int i = 0; i < chunks.length; i++)
        {
            LittleEndian.setInt32(fork, 4 * i, offset);
            offset = store(fork, offset, LZVN_STORED, chunks[i]);
        }
        LittleEndian.setInt32(fork, 4 * chunks.length, offset);
        return fork;
    }

    private static int storedLength(byte[][] chunks)
    {
        return Arrays.stream(chunks).mapToInt(chunk -> chunk == null ? 0 : 1 + chunk.length).sum();
    }

    private static int store(byte[] fork, int offset, byte marker, byte[] chunk)
    {
        if (chunk == null)
        {
            return offset;
        }
        fork[offset] = marker;
        System.arraycopy(chunk, 0, fork, offset + 1, chunk.length);
        return offset + 1 + chunk.length;
    }

    private static byte[] read(HfsPlusCompression compression, long offset, int length) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        compression.read(null, offset, buffer);
        return buffer.array();
    }

    private HfsPlusFile file(byte[] resourceFork)
    {
        CatalogNodeId cnid = new CatalogNodeId(100);
        HfsPlusForkData resources = new HfsPlusForkData(cnid, resourceFork.length, 0, 0)
        {
            @Override
            public void read(HfsPlusFileSystem fileSystem, long offset, ByteBuffer buffer)
            {
                buffer.put(resourceFork, (int) offset, buffer.remaining());
            }
        };
        CatalogFile catalogFile = new CatalogFile(0, cnid, null, resources);
        return new HfsPlusFile(entry)
        {
            @Override
            public CatalogFile getCatalogFile()
            {
                return catalogFile;
            }
        };
    }
}
