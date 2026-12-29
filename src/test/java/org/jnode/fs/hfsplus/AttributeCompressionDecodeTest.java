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
import static org.junit.Assert.assertTrue;

/**
 * The compression types stored in the decmpfs attribute, on hand-built attributes: no test image holds type 1,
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
    public void testNoDataAfterTheHeaderFailsEachRead() throws Exception
    {
        for (HfsPlusCompression compression : Arrays.asList(new AttributeZlibCompression(attribute(new byte[0]), header(100)),
                                                            new AttributeLzvnCompression(attribute(new byte[0]), header(100))))
        {
            assertThrows(ArrayIndexOutOfBoundsException.class, () -> read(compression, 0, 100));

            assertThrows(IOException.class, () -> read(compression, 0, 100));
        }
    }

    @Test
    public void testStoredDataLongerThanTheHeaderSaysReadsUpToThatSize() throws Exception
    {
        assertArrayEquals(Arrays.copyOf(content, 100), read(new AttributeZlibCompression(attribute(stored(content)), header(100)), 0, 100));
        assertArrayEquals(Arrays.copyOf(content, 100), read(new AttributeLzvnCompression(attribute(stored(content)), header(100)), 0, 100));
    }

    @Test
    public void testDamagedSizeIsNotAllocated() throws Exception
    {
        for (HfsPlusCompression compression : Arrays.asList(new AttributeZlibCompression(attribute(deflate(content)), header(Integer.MAX_VALUE)),
                                                            new AttributeLzvnCompression(attribute(stored(content)), header(Integer.MAX_VALUE))))
        {
            assertArrayEquals(content, read(compression, 0, content.length));
            assertThrows("past what the stored data can decode to", IOException.class, () -> read(compression, 1L << 30, 10));
            assertThrows("past the size", IllegalArgumentException.class, () -> read(compression, 1L << 32, 10));
        }
    }

    @Test
    public void testNegativeSizeIsNotAllocated() throws Exception
    {
        // As ints, both sizes would be 2 GiB
        long negative = 0x800000007fffffffL;
        AttributeData damaged = new AttributeData()
        {
            @Override
            public long getSize()
            {
                return negative;
            }

            @Override
            public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest)
            {
                throw new AssertionError("Not read");
            }
        };

        assertThrows(IOException.class, () -> read(new AttributeZlibCompression(attribute(deflate(content)), CompressedForks.header(negative)), 0, 10));
        assertThrows(IOException.class, () -> read(new AttributeLzvnCompression(attribute(stored(content)), CompressedForks.header(negative)), 0, 10));
        assertThrows(IllegalArgumentException.class, () -> read(new AttributeZlibCompression(damaged, header(10)), 0, 10));
        assertThrows(IllegalArgumentException.class, () -> read(new AttributeLzvnCompression(damaged, header(10)), 0, 10));
        assertThrows(IllegalArgumentException.class, () -> read(new AttributeType1Compression.Factory().createDecompressor(null, damaged, header(10)), 0, 10));
    }

    @Test
    public void testReadOverTheEndOfWhatADamagedSizeAllowsGivesZeros() throws Exception
    {
        byte[] stored = {(byte) 0xff, 'a', 'b'};
        byte[] expected = new byte[100];

        for (HfsPlusCompression compression : Arrays.asList(
            new AttributeZlibCompression(attribute(stored), header(Integer.MAX_VALUE)),
            new AttributeLzvnCompression(attribute(stored), header(Integer.MAX_VALUE)),
            new AttributeType1Compression.Factory().createDecompressor(null, attribute(stored), header(Integer.MAX_VALUE))))
        {
            assertArrayEquals(expected, read(compression, 3 * 1032 - 50, 100));
            assertThrows(IOException.class, () -> read(compression, 3 * 1032, 100));
        }
    }

    @Test
    public void testDamagedStoredLengthIsNotAllocated()
    {
        AttributeData damaged = new AttributeData()
        {
            @Override
            public long getSize()
            {
                return Integer.MAX_VALUE;
            }

            @Override
            public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException
            {
                assertTrue("asked for " + dest.remaining(), dest.remaining() <= 128 * 1024);
                throw new IOException("Failed to read in all the data");
            }
        };

        assertThrows(IOException.class, () -> read(new AttributeZlibCompression(damaged, header(100)), 0, 100));
        assertThrows(IOException.class, () -> read(new AttributeLzvnCompression(damaged, header(100)), 0, 100));
        assertThrows(IOException.class, () -> read(new AttributeType1Compression(damaged), 0, 100));
    }

    @Test
    public void testAttributeLongerThanTheLimitIsCut() throws Exception
    {
        byte[] large = randomText(200000);
        int kept = 128 * 1024 - DecmpfsDiskHeader.LENGTH;

        byte[] read = read(new AttributeType1Compression.Factory().createDecompressor(null, attribute(large), header(large.length)), 0, large.length);

        assertArrayEquals(Arrays.copyOf(Arrays.copyOf(large, kept), large.length), read);
    }

    @Test
    public void testType1StoredShorterThanTheHeaderSaysReadsAsZerosAfterIt() throws Exception
    {
        HfsPlusCompression compression = new AttributeType1Compression.Factory().createDecompressor(null, attribute(Arrays.copyOf(content, 100)), header(200));

        assertArrayEquals(Arrays.copyOf(Arrays.copyOf(content, 100), 200), read(compression, 0, 200));
        assertArrayEquals(new byte[50], read(compression, 150, 50));
    }

    @Test
    public void testFirstReadsFromSeveralThreads() throws Exception
    {
        byte[] large = randomText(200000); // Compresses to about 100 KiB, below the longest attribute.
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
        // Not zeros, as a caller's buffer that is used again holds: what is missing must be written as zeros.
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) 'x');
        compression.read(null, offset, ByteBuffer.wrap(bytes));
        return bytes;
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
