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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

/**
 * LZVN files compressed in their decmpfs attribute (type 7), some stored uncompressed behind a 0x06 byte, down to one
 * byte long. macOS reads every file of the image back with this content.
 */
public class LzvnInlineReadTest
{
    private File testFile;
    private FileDevice device;
    private HfsPlusFileSystem fs;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = FileSystemTestUtils.getTestFile("org/jnode/fs/hfsplus/lzvn-inline.dmg");
        device = new FileDevice(testFile, "r");
        fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testStoredBehindTheEndOfStreamOpCode() throws Exception
    {
        assertReads("stored", 1, 3, 6, 7, 8, 12, 15, 16, 17, 24, 100, 3500);
    }

    @Test
    public void testCompressed() throws Exception
    {
        assertReads("lzvn", 16, 17, 24, 100, 3500);
    }

    @Test
    public void testCompressedShorterThan16Bytes() throws Exception
    {
        assertReads("lzvn", 8, 12, 15);
    }

    private void assertReads(String prefix, int... lengths) throws Exception
    {
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 400; i++)
        {
            lines.append("line ").append(i).append(" of the text\n");
        }
        byte[] text = lines.toString().getBytes(StandardCharsets.US_ASCII);
        for (int length : lengths)
        {
            String name = prefix + "-" + length + ".txt";
            HfsPlusFile file = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry(name).getFile();
            assertEquals(name, 7, file.getCompressedData().getCompressionType());
            assertEquals(name, length, file.getLength());
            ByteBuffer content = ByteBuffer.allocate(length);
            file.read(0, content);
            assertArrayEquals(name, Arrays.copyOf(text, length), content.array());
        }
    }
}
