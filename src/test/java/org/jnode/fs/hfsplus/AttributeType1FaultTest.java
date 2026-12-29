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

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.hfsplus.compression.AttributeType1Compression;
import org.jnode.fs.hfsplus.compression.DecmpfsDiskHeader;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/**
 * A type 1 file whose data fails to read once is read again by the next read. (One that fails twice then gives what was
 * read, and zeros: see {@link AttributeCompressionDecodeTest}.)
 */
public class AttributeType1FaultTest
{
    private static final byte[] CONTENT = {1, 2, 3, 4, 5, 6, 7, 8};

    private final Deque<IOException> faults = new ArrayDeque<>();
    private int attempts;

    @Test
    public void testReadsInFullOnceTheFaultHasPassed() throws Exception
    {
        AttributeType1Compression compression = new AttributeType1Compression(attribute());
        faults.add(new IOException("The network drive is away"));

        assertThrows(IOException.class, () -> read(compression));

        assertArrayEquals(CONTENT, read(compression));
        assertArrayEquals(CONTENT, read(compression));
        assertEquals("read once more, then kept", 2, attempts);
    }

    @Test
    public void testInterruptedReadsKeepThrowing() throws Exception
    {
        AttributeType1Compression compression = new AttributeType1Compression(attribute());
        faults.addAll(Arrays.asList(new InterruptedIOException(), new InterruptedIOException()));

        assertThrows(InterruptedIOException.class, () -> read(compression));
        assertThrows(InterruptedIOException.class, () -> read(compression));

        assertArrayEquals(CONTENT, read(compression));
    }

    @Test
    public void testFirstReadThatMeetsTheSameFaultAsAnotherThrowsToo() throws Exception
    {
        // The second first read starts, and fails, while the first is still in its own.
        AttributeType1Compression[] compression = new AttributeType1Compression[1];
        AttributeData attribute = new AttributeData()
        {
            private int started;

            @Override
            public long getSize()
            {
                return DecmpfsDiskHeader.LENGTH + CONTENT.length;
            }

            @Override
            public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException
            {
                if (++started == 1)
                {
                    assertThrows(IOException.class, () -> AttributeType1FaultTest.read(compression[0]));
                }
                throw new IOException("The network drive is away");
            }
        };
        compression[0] = new AttributeType1Compression(attribute);

        assertThrows(IOException.class, () -> read(compression[0]));
    }

    private static byte[] read(AttributeType1Compression compression) throws IOException
    {
        ByteBuffer buffer = ByteBuffer.allocate(CONTENT.length);
        compression.read(null, 0, buffer);
        return buffer.array();
    }

    private AttributeData attribute()
    {
        return new AttributeData()
        {
            @Override
            public long getSize()
            {
                return DecmpfsDiskHeader.LENGTH + CONTENT.length;
            }

            @Override
            public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest) throws IOException
            {
                attempts++;
                dest.put(CONTENT, 0, 3);
                if (!faults.isEmpty())
                {
                    throw faults.remove();
                }
                dest.put(CONTENT, 3, 5);
            }
        };
    }
}
