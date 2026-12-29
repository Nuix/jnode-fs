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

import java.nio.ByteBuffer;
import org.jnode.fs.hfsplus.attributes.AttributeInlineData;
import org.jnode.util.BigEndian;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

/**
 * An attribute stored in the attributes file, on a hand-built record: no test image holds one with a damaged size.
 */
public class AttributeInlineDataTest
{
    private static final byte[] CONTENT = {1, 2, 3, 4};

    @Test
    public void testReadsItsData() throws Exception
    {
        assertHoldsItsData(new AttributeInlineData(record(CONTENT.length), 0));
    }

    @Test
    public void testDamagedSizeIsCutToTheRecord() throws Exception
    {
        assertHoldsItsData(new AttributeInlineData(record(0x7ffffff0), 0));
        assertHoldsItsData(new AttributeInlineData(record(0xffffffff), 0));
    }

    private static void assertHoldsItsData(AttributeInlineData attribute) throws Exception
    {
        assertEquals(CONTENT.length, attribute.getSize());
        ByteBuffer read = ByteBuffer.allocate(CONTENT.length);
        attribute.read(null, 0, read);
        assertArrayEquals(CONTENT, read.array());
    }

    private static byte[] record(int size)
    {
        byte[] record = new byte[0x10 + CONTENT.length];
        BigEndian.setInt32(record, 0xc, size);
        System.arraycopy(CONTENT, 0, record, 0x10, CONTENT.length);
        return record;
    }
}
