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

import java.io.Closeable;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.hfsplus.compression.CompressedAttributeData;
import org.jnode.fs.hfsplus.compression.DecmpfsDiskHeader;
import org.jnode.fs.hfsplus.compression.HfsPlusCompression;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Two threads that both make a compressed file's first read may each make a decompressor: one is kept and closed with
 * the file's data, the other is closed at once.
 */
public class CompressedDataFirstReadsTest
{
    private final List<Decompressor> made = new CopyOnWriteArrayList<>();
    private final CyclicBarrier bothMaking = new CyclicBarrier(2);

    private volatile RuntimeException closeFailure;
    private File testFile;
    private FileDevice device;
    private HfsPlusFileSystem fs;
    private HfsPlusFile file;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = FileSystemTestUtils.getTestFile("org/jnode/fs/hfsplus/compressed.dd");
        device = new FileDevice(testFile, "r");
        fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
        file = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("zlib.txt").getFile();
        fs.getRegisteredCompressionTypes().put(DecmpfsDiskHeader.COMPRESSION_TYPE_ZLIB, (owner, attributeData, header) ->
        {
            try
            {
                bothMaking.await(10, TimeUnit.SECONDS);
            }
            catch (Exception e)
            {
                throw new IllegalStateException(e);
            }
            Decompressor decompressor = new Decompressor();
            made.add(decompressor);
            return decompressor;
        });
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testFirstReadsOfTheSameData() throws Exception
    {
        AttributeData attributeData = fs.getAttributes().getAttribute(file.getCatalogFile().getFileId(), DecmpfsDiskHeader.DECMPFS_ATTRIBUTE_NAME);
        CompressedAttributeData data = new CompressedAttributeData(fs, file, attributeData);

        readTwice(() -> data.read(fs, 0, ByteBuffer.allocate(1)));

        assertOneOpenUntilClosed(data);
    }

    @Test
    public void testFirstReadsOfTheSameFile() throws Exception
    {
        readTwice(() -> file.read(0, ByteBuffer.allocate(1)));

        assertOneOpenUntilClosed(file.getCompressedData());
    }

    @Test
    public void testSpareThatFailsToCloseDoesNotFailItsRead() throws Exception
    {
        closeFailure = new IllegalStateException("Close failed");

        readTwice(() -> file.read(0, ByteBuffer.allocate(1)));

        assertEquals(2, made.size());
    }

    private void readTwice(Read read) throws Exception
    {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try
        {
            CyclicBarrier start = new CyclicBarrier(2);
            Future<?> first = executor.submit(() -> readAfter(start, read));
            Future<?> second = executor.submit(() -> readAfter(start, read));
            first.get();
            second.get();
        }
        finally
        {
            executor.shutdownNow();
        }
    }

    private static Void readAfter(CyclicBarrier start, Read read) throws Exception
    {
        start.await(10, TimeUnit.SECONDS);
        read.run();
        return null;
    }

    private void assertOneOpenUntilClosed(CompressedAttributeData data) throws Exception
    {
        assertEquals(2, made.size());
        assertEquals("closed after the reads", 1, made.stream().filter(decompressor -> decompressor.closes == 1).count());

        data.close();

        assertEquals("closed with the data", 2, made.stream().filter(decompressor -> decompressor.closes == 1).count());
    }

    private interface Read
    {
        void run() throws Exception;
    }

    private final class Decompressor implements HfsPlusCompression, Closeable
    {
        private volatile int closes;

        @Override
        public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest)
        {
            dest.put(new byte[dest.remaining()]);
        }

        @Override
        public synchronized void close()
        {
            closes++;
            if (closeFailure != null)
            {
                throw closeFailure;
            }
        }
    }
}
