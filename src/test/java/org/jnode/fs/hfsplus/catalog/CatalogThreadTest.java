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

package org.jnode.fs.hfsplus.catalog;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * {@link CatalogThread} read from on-disk thread records, which hold only as many name characters as the name has.
 */
public class CatalogThreadTest
{
    @Test
    public void testReadsAShortRecord()
    {
        CatalogThread thread = new CatalogThread(record(18, "iNode27", 7));

        assertThat(thread.getParentId().getId(), is(18L));
        assertThat(thread.getNodeName().getUnicodeString(), is("iNode27"));
    }

    @Test
    public void testReadsARecordWithTheLongestName()
    {
        char[] name = new char[CatalogThread.MAX_NAME_LENGTH];
        Arrays.fill(name, 'n');
        byte[] data = record(2, new String(name), name.length);
        assertThat(data.length, is(520));

        assertThat(new CatalogThread(data).getNodeName().getLength(), is(CatalogThread.MAX_NAME_LENGTH));
    }

    @Test
    public void testRejectsANameLengthOverTheLimit()
    {
        char[] name = new char[CatalogThread.MAX_NAME_LENGTH + 1];
        Arrays.fill(name, 'n');

        assertThrows(IllegalArgumentException.class, () -> new CatalogThread(record(2, new String(name), name.length)));
    }

    @Test
    public void testRejectsANameLengthPastTheEndOfTheRecord()
    {
        assertThrows(IllegalArgumentException.class, () -> new CatalogThread(record(18, "iNode27", 8)));
    }

    @Test
    public void testRejectsARecordTooShortForItsFields()
    {
        assertThrows(IllegalArgumentException.class, () -> new CatalogThread(new byte[9]));
    }

    /**
     * Builds an on-disk file thread record whose name length field says {@code nameLength}.
     */
    private static byte[] record(long parent, String name, int nameLength)
    {
        ByteBuffer buffer = ByteBuffer.allocate(10 + name.length() * 2)
            .putShort((short) CatalogFile.RECORD_TYPE_FILE_THREAD)
            .putShort((short) 0)
            .putInt((int) parent)
            .putShort((short) nameLength);
        for (char c : name.toCharArray())
        {
            buffer.putChar(c);
        }
        return buffer.array();
    }
}
