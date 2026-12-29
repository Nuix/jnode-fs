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
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.Deflater;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.hfsplus.compression.AttributeLzvnCompression;
import org.jnode.fs.hfsplus.compression.AttributeType1Compression;
import org.jnode.fs.hfsplus.compression.AttributeZlibCompression;
import org.jnode.fs.hfsplus.compression.DecmpfsDiskHeader;
import org.jnode.fs.hfsplus.compression.HfsPlusCompression;
import org.jnode.util.LittleEndian;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;

/**
 * The compression types stored in the decmpfs attribute, on hand-built attributes: no test image holds types 1 and 7,
 * a damaged stream, or a file large enough for threads to meet while it is decoded.
 */
public class AttributeCompressionDecodeTest
{
    private static final int THREADS = 4;

    private final byte[] content = randomText(20000);

    @Test
    public void testType1ReadsPastTheEndOfTheLastRead() throws Exception
    {
        assertReadsPastTheEndOfTheLastRead(new AttributeType1Compression(attribute(content)));
    }

    @Test
    public void testZlibReadsPastTheEndOfTheLastRead() throws Exception
    {
        assertReadsPastTheEndOfTheLastRead(new AttributeZlibCompression(attribute(deflate(content)), header(content.length)));
    }

    @Test
    public void testLzvnReadsPastTheEndOfTheLastRead() throws Exception
    {
        assertReadsPastTheEndOfTheLastRead(new AttributeLzvnCompression(attribute(stored(content)), header(content.length)));
    }

    @Test
    public void testZlibWithABadChecksumReadsAfterTheFirstFailure() throws Exception
    {
        byte[] compressed = deflate(content);
        compressed[compressed.length - 1] ^= 1;
        HfsPlusCompression compression = new AttributeZlibCompression(attribute(compressed), header(content.length));

        assertThrows(IllegalStateException.class, () -> read(compression, 0, content.length));

        assertArrayEquals(content, read(compression, 0, content.length));
    }

    @Test
    public void testLzvnCutShortReadsWhatDecodedAfterTheFirstFailure() throws Exception
    {
        // A literal of 16 bytes (0xe0, its length less 16), then an op-code whose second byte is missing.
        byte[] compressed = new byte[19];
        compressed[0] = (byte) 0xe0;
        System.arraycopy(content, 0, compressed, 2, 16);
        compressed[18] = (byte) 0xe0;
        HfsPlusCompression compression = new AttributeLzvnCompression(attribute(compressed), header(100));

        assertThrows(IllegalStateException.class, () -> read(compression, 0, 100));

        assertArrayEquals(Arrays.copyOf(content, 16), read(compression, 0, 16));
    }

    @Test
    public void testType1CutShortReadsWhatWasReadAfterTheFirstFailure() throws Exception
    {
        AttributeData damaged = new AttributeData()
        {
            @Override
            public long getSize()
            {
                return DecmpfsDiskHeader.LENGTH + 100;
            }

            @Override
            public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException
            {
                dest.put(content, 0, 40);
                throw new IOException("Failed to read in all the data");
            }
        };
        HfsPlusCompression compression = new AttributeType1Compression(damaged);

        assertThrows(IOException.class, () -> read(compression, 0, 100));

        assertArrayEquals(Arrays.copyOf(Arrays.copyOf(content, 40), 100), read(compression, 0, 100));
    }

    @Test
    public void testNoDataAfterTheHeaderReadsAsZerosAfterTheFirstFailure() throws Exception
    {
        for (HfsPlusCompression compression : Arrays.asList(new AttributeZlibCompression(attribute(new byte[0]), header(100)),
                                                            new AttributeLzvnCompression(attribute(new byte[0]), header(100))))
        {
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> read(compression, 0, 100));

            assertArrayEquals(new byte[100], read(compression, 0, 100));
        }
    }

    @Test
    public void testStoredDataLongerThanTheHeaderSaysReadsUpToThatSize() throws Exception
    {
        assertArrayEquals(Arrays.copyOf(content, 100), read(new AttributeZlibCompression(attribute(stored(content)), header(100)), 0, 100));
        assertArrayEquals(Arrays.copyOf(content, 100), read(new AttributeLzvnCompression(attribute(stored(content)), header(100)), 0, 100));
    }

    @Test
    public void testFirstReadsFromSeveralThreads() throws Exception
    {
        byte[] large = randomText(1000000);
        AttributeData attribute = attribute(deflate(large));
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        try
        {
            for (int round = 0; round < 20; round++)
            {
                HfsPlusCompression compression = new AttributeZlibCompression(attribute, header(large.length));
                CyclicBarrier start = new CyclicBarrier(THREADS);
                List<Future<byte[]>> reads = new ArrayList<>();
                for (int i = 0; i < THREADS; i++)
                {
                    // The threads start a little apart, so that some find the data while another is still decoding it.
                    long delay = i * 500000L;
                    reads.add(executor.submit(() ->
                    {
                        start.await();
                        LockSupport.parkNanos(delay);
                        return read(compression, 0, large.length);
                    }));
                }
                for (Future<byte[]> read : reads)
                {
                    assertArrayEquals(large, read.get());
                }
            }
        }
        finally
        {
            executor.shutdownNow();
        }
    }

    private void assertReadsPastTheEndOfTheLastRead(HfsPlusCompression compression) throws Exception
    {
        assertArrayEquals(Arrays.copyOf(content, 10), read(compression, 0, 10));
        assertArrayEquals(Arrays.copyOfRange(content, 1000, 1100), read(compression, 1000, 100));
        assertArrayEquals(content, read(compression, 0, content.length));
    }

    private static byte[] read(HfsPlusCompression compression, long offset, int length) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        compression.read(null, offset, buffer);
        return buffer.array();
    }

    private static byte[] randomText(int length)
    {
        byte[] text = new byte[length];
        Random random = new Random(13933);
        for (int i = 0; i < length; i++)
        {
            text[i] = (byte) ('a' + random.nextInt(16));
        }
        return text;
    }

    private static byte[] stored(byte[] content)
    {
        byte[] stored = new byte[content.length + 1];
        stored[0] = (byte) 0xff;
        System.arraycopy(content, 0, stored, 1, content.length);
        return stored;
    }

    private static byte[] deflate(byte[] content)
    {
        Deflater deflater = new Deflater();
        deflater.setInput(content);
        deflater.finish();
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!deflater.finished())
        {
            compressed.write(buffer, 0, deflater.deflate(buffer));
        }
        deflater.end();
        return compressed.toByteArray();
    }

    private static DecmpfsDiskHeader header(int uncompressedSize)
    {
        byte[] header = new byte[DecmpfsDiskHeader.LENGTH];
        LittleEndian.setInt32(header, 8, uncompressedSize);
        return new DecmpfsDiskHeader(header, 0);
    }

    private static AttributeData attribute(byte[] compressed)
    {
        return new AttributeData()
        {
            @Override
            public long getSize()
            {
                return DecmpfsDiskHeader.LENGTH + compressed.length;
            }

            @Override
            public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest)
            {
                dest.put(compressed, (int) fileOffset - DecmpfsDiskHeader.LENGTH, dest.remaining());
            }
        };
    }
}
