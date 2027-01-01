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
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

/**
 * A file compressed in its decmpfs attribute (zlib, type 3) reads the right bytes when a read starts past the end of the
 * one before it, and when several threads read it at once.
 */
public class AttributeCompressionReadTest
{
    private static final int THREADS = 8;

    private File testFile;
    private FileDevice device;
    private HfsPlusFile file;
    private byte[] expected;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = FileSystemTestUtils.getTestFile("org/jnode/fs/hfsplus/compressed.dd");
        device = new FileDevice(testFile, "r");
        HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
        file = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("zlib.txt").getFile();
        expected = read(0, (int) file.getLength());
        assertEquals("e63c9b3344d96dbd6c5ddd0debde06f0", new BigInteger(1, MessageDigest.getInstance("MD5").digest(expected)).toString(16));
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testReadPastTheEndOfTheLastRead() throws Exception
    {
        read(0, 10);

        assertArrayEquals(Arrays.copyOfRange(expected, 1000, 1100), read(1000, 100));
    }

    @Test
    public void testReadsFromSeveralThreads() throws Exception
    {
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        try
        {
            List<Future<?>> readers = IntStream.range(0, THREADS)
                .mapToObj(seed -> executor.submit(() -> readAtRandom(seed)))
                .collect(Collectors.toList());
            for (Future<?> reader : readers)
            {
                reader.get();
            }
        }
        finally
        {
            executor.shutdownNow();
        }
    }

    private Void readAtRandom(int seed) throws Exception
    {
        Random random = new Random(seed);
        for (int i = 0; i < 5000; i++)
        {
            int offset = random.nextInt(expected.length);
            int length = 1 + random.nextInt(expected.length - offset);
            assertArrayEquals(Arrays.copyOfRange(expected, offset, offset + length), read(offset, length));
        }
        return null;
    }

    private byte[] read(long offset, int length) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        file.read(offset, buffer);
        return buffer.array();
    }
}
