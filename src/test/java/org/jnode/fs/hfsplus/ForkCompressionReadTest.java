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
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Random;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertArrayEquals;

/**
 * Files compressed in their resource fork (zlib, type 4, and LZVN, type 8) read the same bytes whatever the offset and
 * length of each read. The {@code mixed} files hold chunks that compress and chunks that do not, which are stored
 * uncompressed. The expected MD5s are those of the original files, which macOS also reads back from the image.
 */
public class ForkCompressionReadTest
{
    private static final String MIXED_MD5 = "ba53da574ccd6d804eca9a0dabb1d367";
    private static final String TEXT_MD5 = "2dc4428ee358d47fd90dffed55e50aac";
    private static final int CHUNK = 0x10000;

    private File testFile;
    private FileDevice device;
    private HfsPlusFileSystem fs;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = FileSystemTestUtils.getTestFile("org/jnode/fs/hfsplus/fork-compressed-chunks.dmg");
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
    public void testZlibWithUncompressedChunks() throws Exception
    {
        assertReadsTheSameInAnyPieces("zlib-mixed.bin", MIXED_MD5);
    }

    @Test
    public void testZlib() throws Exception
    {
        assertReadsTheSameInAnyPieces("zlib-text.txt", TEXT_MD5);
    }

    @Test
    public void testLzvnWithUncompressedChunks() throws Exception
    {
        assertReadsTheSameInAnyPieces("lzvn-mixed.bin", MIXED_MD5);
    }

    @Test
    public void testLzvn() throws Exception
    {
        assertReadsTheSameInAnyPieces("lzvn-text.txt", TEXT_MD5);
    }

    private void assertReadsTheSameInAnyPieces(String name, String md5) throws Exception
    {
        // Whole chunks from a chunk start always read right, so they give the expected content.
        byte[] expected = readInPieces(name, CHUNK);
        assertThat(name + " in whole chunks", md5(expected), is(md5));

        for (int pieceSize : new int[] {40000, CHUNK - 1, CHUNK + 1, 3 * CHUNK, expected.length})
        {
            assertArrayEquals(name + " in pieces of " + pieceSize, expected, readInPieces(name, pieceSize));
        }

        HfsPlusFile file = file(name);
        Random random = new Random(13933);
        for (int i = 0; i < 200; i++)
        {
            int offset = random.nextInt(expected.length);
            int length = 1 + random.nextInt(expected.length - offset);
            assertArrayEquals(name + " at " + offset + " for " + length,
                Arrays.copyOfRange(expected, offset, offset + length), read(file, offset, length));
        }
    }

    private byte[] readInPieces(String name, int pieceSize) throws IOException
    {
        HfsPlusFile file = file(name);
        ByteBuffer content = ByteBuffer.allocate((int) file.getLength());
        while (content.hasRemaining())
        {
            content.put(read(file, content.position(), Math.min(pieceSize, content.remaining())));
        }
        return content.array();
    }

    private static byte[] read(HfsPlusFile file, long offset, int length) throws IOException
    {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        file.read(offset, buffer);
        return buffer.array();
    }

    private HfsPlusFile file(String name) throws IOException
    {
        return (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry(name).getFile();
    }

    private static String md5(byte[] content) throws Exception
    {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("MD5").digest(content))
        {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}
