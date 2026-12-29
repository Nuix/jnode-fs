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
import java.nio.ByteBuffer;
import java.util.Arrays;

import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.hfsplus.attributes.AttributeForkData;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/**
 * Extended attributes too long for the attributes file, which are stored in blocks of their own.
 */
public class AttributeForkDataTest extends AttributeForkDataTestCase
{
    @Test
    public void testReadsTheWholeAttribute() throws Exception
    {
        StringBuilder expected = new StringBuilder();
        for (int i = 0; i < LINES; i++)
        {
            expected.append("line ").append(i).append(" of the attribute\n");
        }

        AttributeData attribute = attribute("large");

        assertEquals(AttributeForkData.class, attribute.getClass());
        assertEquals(expected.length(), attribute.getSize());
        assertEquals(expected.toString(), read(attribute, 0, expected.length()));
        assertEquals(expected.substring(100_001, 100_101), read(attribute, 100_001, 100));
    }

    @Test
    public void testInlineAttributeOfTheSameFile() throws Exception
    {
        AttributeData attribute = attribute("small");

        assertEquals("a small attribute", read(attribute, 0, (int) attribute.getSize()));
    }

    @Test
    public void testReadsEachExtentOfAFragmentedAttribute() throws Exception
    {
        // All 8 extents used: nothing past them is looked up.
        int blockSize = fs.getVolumeHeader().getBlockSize();
        int[] blocks = {9, 4, 6, 7, 5, 11, 3, 8};
        ByteBuffer expected = ByteBuffer.allocate(8 * blockSize);
        for (int block : blocks)
        {
            expected.limit(expected.position() + blockSize);
            fs.getApi().read((long) block * blockSize, expected);
        }
        AttributeData attribute = forkAttribute(8L * blockSize, blocks, 1);

        assertArrayEquals(expected.array(), readBytes(attribute, 0, 8 * blockSize));
        assertArrayEquals(Arrays.copyOfRange(expected.array(), blockSize - 10, 3 * blockSize + 10),
            readBytes(attribute, blockSize - 10, 2 * blockSize + 20));
        assertThrows(IOException.class, () -> readBytes(attribute, 8L * blockSize - 1, 2));
    }

    @Test
    public void testReadOutsideTheAttributeFails() throws Exception
    {
        AttributeData attribute = attribute("large");
        long size = attribute.getSize();

        assertThrows(IOException.class, () -> readBytes(attribute, size - 5, 6));
        assertThrows(IOException.class, () -> readBytes(attribute, size + 5, 1));
        assertThrows(IOException.class, () -> readBytes(attribute, -5, 10));
        assertEquals("ute\n", read(attribute, size - 4, 4));
    }

    @Test
    public void testReadPastTheExtentsInTheRecordFails()
    {
        // The other two blocks would be in extent records, which are not read.
        int blockSize = fs.getVolumeHeader().getBlockSize();
        AttributeData attribute = forkAttribute(3L * blockSize, new int[]{1}, 1);

        IOException failure = assertThrows(IOException.class, () -> readBytes(attribute, 0, 3 * blockSize));

        assertEquals("The attribute's record locates only " + blockSize + " bytes of it, not " + 3 * blockSize
            + "; if it has more than 8 extents, the others are not read", failure.getMessage());
    }
}
