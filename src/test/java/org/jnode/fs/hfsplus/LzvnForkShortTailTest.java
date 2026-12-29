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
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * LZVN files compressed in their resource fork (type 8) whose last chunk holds a few bytes. macOS stores such a chunk
 * uncompressed, behind a 0x06 byte that is also LZVN's end-of-stream op-code, which takes 8 bytes. The MD5s are those of
 * the original files, which macOS also reads back from the image.
 */
public class LzvnForkShortTailTest
{
    private File testFile;
    private FileDevice device;
    private HfsPlusFileSystem fs;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = FileSystemTestUtils.getTestFile("org/jnode/fs/hfsplus/lzvn-fork-short-tails.dmg");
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
    public void testLastChunkOfOneByte() throws Exception
    {
        assertReads("lzvn-tail-1.txt", 65537, "3d5e3ee9bae743fa6505436d80e48c18");
    }

    @Test
    public void testLastChunkOfThreeBytes() throws Exception
    {
        assertReads("lzvn-tail-3.txt", 65539, "40e30c25aab1e88b544a8b4b187171ad");
    }

    @Test
    public void testLastChunkOfSixBytes() throws Exception
    {
        assertReads("lzvn-tail-6.txt", 65542, "ed98518505aa781c7b6c294cb619be45");
    }

    @Test
    public void testLastChunkOfSevenBytes() throws Exception
    {
        assertReads("lzvn-tail-7.txt", 65543, "6b975c09aee3acc83ec5d4ba5ac8ec46");
    }

    private void assertReads(String name, int length, String md5) throws Exception
    {
        HfsPlusFile file = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry(name).getFile();
        assertEquals(length, file.getLength());
        ByteBuffer content = ByteBuffer.allocate(length);
        file.read(0, content);
        byte[] digest = MessageDigest.getInstance("MD5").digest(content.array());
        assertEquals(md5, String.format("%032x", new BigInteger(1, digest)));
    }
}
