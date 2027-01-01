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
import org.jnode.fs.hfsplus.compression.AttributeLzvnCompression;
import org.jnode.fs.hfsplus.compression.HfsPlusCompression;
import org.jnode.fs.hfsplus.compression.LzvnForkCompression;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;

/**
 * LZVN data that decodes to less than the header says reads as zeros after it. The decoder copies 8 bytes at a time, so
 * it leaves some of the stored data there.
 */
public class LzvnShortDataTest
{
    /** One literal byte, then the end-of-stream op-code. */
    private static final byte[] ONE_BYTE = {(byte) 0xe1, 'a', 0x06, 0, 0, 0, 0, 0, 0, 0};
    private static final byte[] EXPECTED = Arrays.copyOf(new byte[] {'a'}, 100);

    private File testFile;
    private FileDevice device;
    private HfsPlusEntry entry;

    @Before
    public void setUp() throws Exception
    {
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
    public void testInAnAttribute() throws Exception
    {
        assertZerosAfterTheData(new AttributeLzvnCompression.Factory()
            .createDecompressor(null, CompressedForks.attribute(ONE_BYTE), CompressedForks.header(EXPECTED.length)));
    }

    @Test
    public void testInAResourceFork() throws Exception
    {
        // The chunk's offset, which is also the length of the table, then the end of the chunk.
        ByteBuffer fork = ByteBuffer.allocate(8 + ONE_BYTE.length);
        fork.put(0, (byte) 8).put(4, (byte) (8 + ONE_BYTE.length));
        fork.position(8);
        fork.put(ONE_BYTE);

        HfsPlusFile file = CompressedForks.file(entry, fork.array());
        assertZerosAfterTheData(new LzvnForkCompression.Factory()
            .createDecompressor(file, null, CompressedForks.header(EXPECTED.length)));
    }

    private static void assertZerosAfterTheData(HfsPlusCompression compression) throws Exception
    {
        ByteBuffer read = ByteBuffer.allocate(EXPECTED.length);
        compression.read(null, 0, read);
        assertArrayEquals(EXPECTED, read.array());
    }
}
