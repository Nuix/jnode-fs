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
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.hfsplus.attributes.AttributeForkData;
import org.jnode.fs.service.FileSystemService;
import org.jnode.util.BigEndian;
import org.junit.After;
import org.junit.Before;

/**
 * A volume with a file that has an extended attribute stored in blocks of its own, and records made by hand for others.
 */
public abstract class AttributeForkDataTestCase
{
    static final int LINES = 8000;

    File testFile;
    FileDevice device;
    HfsPlusFileSystem fs;
    HfsPlusFile file;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = FileSystemTestUtils.getTestFile("org/jnode/fs/hfsplus/fork-attribute.dmg");
        device = new FileDevice(testFile, "r");
        fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
        file = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("large-attribute.txt").getFile();
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    AttributeData attribute(String name) throws IOException
    {
        return fs.getAttributes().getAttribute(file.getCatalogFile().getFileId(), name);
    }

    String read(AttributeData attribute, long offset, int length) throws IOException
    {
        return new String(readBytes(attribute, offset, length), StandardCharsets.US_ASCII);
    }

    byte[] readBytes(AttributeData attribute, long offset, int length) throws IOException
    {
        ByteBuffer data = ByteBuffer.allocate(length);
        attribute.read(fs, offset, data);
        return data.array();
    }

    AttributeData forkAttribute(long size, int[] starts, int blockCount)
    {
        return new AttributeForkData(file.getCatalogFile().getFileId(), forkRecord(size, starts, blockCount), 0);
    }

    static byte[] forkRecord(long size, int[] starts, int blockCount)
    {
        byte[] record = new byte[8 + HfsPlusForkData.FORK_DATA_LENGTH];
        BigEndian.setInt32(record, 0, (int) AttributeData.ATTRIBUTE_FORK_DATA);
        BigEndian.setInt64(record, 8, size);
        BigEndian.setInt32(record, 20, starts.length * blockCount);
        for (int i = 0; i < starts.length; i++)
        {
            BigEndian.setInt32(record, 24 + 8 * i, starts[i]);
            BigEndian.setInt32(record, 28 + 8 * i, blockCount);
        }
        return record;
    }
}
