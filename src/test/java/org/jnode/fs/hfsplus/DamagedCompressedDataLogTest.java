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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.DeflaterOutputStream;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.compression.AttributeLzvnCompression;
import org.jnode.fs.hfsplus.compression.AttributeZlibCompression;
import org.jnode.fs.hfsplus.compression.HfsPlusCompression;
import org.jnode.fs.hfsplus.compression.HfsPlusCompressionFactory;
import org.jnode.fs.hfsplus.compression.LzvnForkCompression;
import org.jnode.fs.hfsplus.compression.ZlibForkCompression;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/**
 * Compressed data that decodes to less than the file holds reads as zeros after it, and that is logged as a warning,
 * once per open file, with the file's CNID.
 */
public class DamagedCompressedDataLogTest
{
    private static final int CHUNK = 0x10000;
    private static final String[] WARNING = {" WARN ", "CNID " + CompressedForks.CNID, "zeros"};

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
    public void testShortForkChunkIsLoggedOnce() throws Exception
    {
        byte[] half = Arrays.copyOf(content, 10);
        assertWarnings(1, new ZlibForkCompression.Factory(), CompressedForks.zlibFork(half, content), 2 * CHUNK);
        assertWarnings(1, new LzvnForkCompression.Factory(), CompressedForks.lzvnFork(half, content), 2 * CHUNK);
    }

    @Test
    public void testShortLastForkChunkIsNotLogged() throws Exception
    {
        byte[] tail = Arrays.copyOf(content, 10);
        assertWarnings(0, new ZlibForkCompression.Factory(), CompressedForks.zlibFork(content, tail), CHUNK + 10);
        assertWarnings(0, new LzvnForkCompression.Factory(), CompressedForks.lzvnFork(content, tail), CHUNK + 10);
    }

    @Test
    public void testShortInlineDataIsLoggedOnce() throws Exception
    {
        assertInlineWarnings(1, new AttributeZlibCompression.Factory(), deflate(100), 200);
        assertInlineWarnings(1, new AttributeZlibCompression.Factory(), stored(0xff, 100), 200);
        assertInlineWarnings(1, new AttributeLzvnCompression.Factory(), stored(0x06, 100), 200);
    }

    @Test
    public void testWholeInlineDataIsNotLogged() throws Exception
    {
        assertInlineWarnings(0, new AttributeZlibCompression.Factory(), deflate(200), 200);
        assertInlineWarnings(0, new AttributeZlibCompression.Factory(), stored(0xff, 200), 200);
        assertInlineWarnings(0, new AttributeLzvnCompression.Factory(), stored(0x06, 200), 200);
    }

    @Test
    public void testInlineDataThatFailsToDecodeIsLogged() throws Exception
    {
        byte[] damaged = deflate(200);
        damaged[damaged.length - 1] ^= 1;
        try (StandardErrorCapture log = new StandardErrorCapture())
        {
            HfsPlusCompression compression = inline(new AttributeZlibCompression.Factory(), damaged, 200);

            assertThrows(IllegalStateException.class, () -> read(compression, 0, 200));
            assertArrayEquals(Arrays.copyOf(content, 200), read(compression, 0, 200));

            assertEquals(1, log.linesContaining(WARNING));
        }
    }

    private void assertWarnings(int expected, HfsPlusCompressionFactory factory, byte[] fork, int length) throws Exception
    {
        try (StandardErrorCapture log = new StandardErrorCapture())
        {
            HfsPlusCompression compression = factory.createDecompressor(CompressedForks.file(entry, fork), null, CompressedForks.header(length));
            read(compression, 0, length);
            read(compression, 5, 100);

            assertEquals(factory.getClass().getName(), expected, log.linesContaining(WARNING));
        }
    }

    private void assertInlineWarnings(int expected, HfsPlusCompressionFactory factory, byte[] compressed, int length) throws Exception
    {
        try (StandardErrorCapture log = new StandardErrorCapture())
        {
            HfsPlusCompression compression = inline(factory, compressed, length);
            read(compression, 0, length);
            read(compression, 5, 100);

            assertEquals(factory.getClass().getName(), expected, log.linesContaining(WARNING));
        }
    }

    private HfsPlusCompression inline(HfsPlusCompressionFactory factory, byte[] compressed, int length)
    {
        return factory.createDecompressor(CompressedForks.file(entry, new byte[0]), CompressedForks.attribute(compressed),
            CompressedForks.header(length));
    }

    private byte[] stored(int marker, int length)
    {
        byte[] stored = Arrays.copyOf(content, length + 1);
        stored[0] = (byte) marker;
        return stored;
    }

    private byte[] deflate(int length) throws Exception
    {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(compressed))
        {
            deflater.write(content, 0, length);
        }
        return compressed.toByteArray();
    }

    private static byte[] read(HfsPlusCompression compression, long offset, int length) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        compression.read(null, offset, buffer);
        return buffer.array();
    }
}
