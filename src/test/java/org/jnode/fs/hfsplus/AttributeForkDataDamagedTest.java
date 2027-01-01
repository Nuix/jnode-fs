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
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.hfsplus.attributes.AttributeForkData;
import org.jnode.fs.hfsplus.attributes.Attributes;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.util.BigEndian;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Damaged records of extended attributes that are stored in blocks of their own: a caller must not allocate a damaged
 * size, nor get bytes that are not the attribute's.
 */
public class AttributeForkDataDamagedTest extends AttributeForkDataTestCase
{
    @Test
    public void testDamagedSizeFailsBeforeItIsAllocated() throws Exception
    {
        damageRecord(-1);

        IOException failure = assertThrows(IOException.class, () -> attribute("large"));

        assertTrue(failure.getMessage(), failure.getMessage().startsWith("The attribute's record locates only "));
    }

    @Test
    public void testExtentPastTheVolumeFailsBeforeTheSizeIsAllocated() throws Exception
    {
        damageRecord(0x7fffffff);

        IOException failure = assertThrows(IOException.class, () -> attribute("large"));

        assertTrue(failure.getMessage(), failure.getMessage().startsWith("The attribute's record has a damaged extent"));
    }

    @Test
    public void testExtentsLongerThanTheVolumeInAllFail()
    {
        // Each is inside the volume, over the same blocks.
        int blocks = (int) fs.getVolumeHeader().getTotalBlocks() - 1;
        int size = (blocks + 1) * fs.getVolumeHeader().getBlockSize();
        AttributeData attribute = forkAttribute(size, new int[]{1, 1}, blocks);

        assertDamagedExtent(attribute, size);
    }

    @Test
    public void testExtentWithoutAStartFails()
    {
        int size = 2 * fs.getVolumeHeader().getBlockSize();
        AttributeData attribute = forkAttribute(size, new int[]{9, 0, 4}, 1);

        assertDamagedExtent(attribute, size);
    }

    @Test
    public void testDamagedExtentAfterTheAttributesEndDoesNoHarm() throws Exception
    {
        int blockSize = fs.getVolumeHeader().getBlockSize();
        AttributeData attribute = forkAttribute(blockSize, new int[]{9, 0, 0x7fffffff}, 1);
        ByteBuffer expected = ByteBuffer.allocate(blockSize);
        fs.getApi().read(9L * blockSize, expected);

        assertArrayEquals(expected.array(), readBytes(attribute, 0, blockSize));
    }

    @Test
    public void testExtentPastTheDeviceFailsWhateverTheVolumeHeaderSays() throws Exception
    {
        // The number of blocks in the volume header, at 1024.
        byte[] image = Files.readAllBytes(testFile.toPath());
        BigEndian.setInt32(image, 1024 + 44, 0x7fffffff);
        Files.write(testFile.toPath(), image);
        HfsPlusFileSystem damaged = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName())
            .getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
        int blocks = image.length / damaged.getVolumeHeader().getBlockSize();
        AttributeData attribute = forkAttribute(10, new int[]{blocks}, 1);

        IOException failure = assertThrows(IOException.class, () -> attribute.read(damaged, 0, ByteBuffer.allocate(10)));

        assertTrue(failure.getMessage(), failure.getMessage().contains("damaged extent"));
    }

    @Test
    public void testExtentLongerThanTheRecordsTotalAllowsFails() throws Exception
    {
        // The second extent's data would be one block further on in the attribute than it is.
        int blockSize = fs.getVolumeHeader().getBlockSize();
        byte[] record = forkRecord(2L * blockSize, new int[]{9, 4}, 1);
        assertEquals(2 * blockSize, readBytes(new AttributeForkData(file.getCatalogFile().getFileId(), record, 0), 0, 2 * blockSize).length);
        for (int damagedCount : new int[]{2, 3, 50})
        {
            BigEndian.setInt32(record, 28, damagedCount);
            AttributeData damaged = new AttributeForkData(file.getCatalogFile().getFileId(), record, 0);

            IOException failure = assertThrows(IOException.class, () -> readBytes(damaged, 0, 2 * blockSize));

            assertTrue(failure.getMessage(), failure.getMessage().contains("more than its total of 2"));
        }
    }

    @Test
    public void testDamagedTotalOfAnAttributeInOneExtentDoesNoHarm() throws Exception
    {
        int blockSize = fs.getVolumeHeader().getBlockSize();
        byte[] record = forkRecord(blockSize, new int[]{9}, 1);
        BigEndian.setInt32(record, 20, 0);
        ByteBuffer expected = ByteBuffer.allocate(blockSize);
        fs.getApi().read(9L * blockSize, expected);

        AttributeData attribute = new AttributeForkData(file.getCatalogFile().getFileId(), record, 0);

        assertArrayEquals(expected.array(), readBytes(attribute, 0, blockSize));
    }

    @Test
    public void testDamagedRecordsFailTheLookupWithAnIOException() throws Exception
    {
        int blockSize = fs.getVolumeHeader().getBlockSize();
        byte[] extents = new byte[72];
        BigEndian.setInt32(extents, 0, (int) AttributeData.ATTRIBUTE_EXTENTS);
        byte[] inline = new byte[12];
        BigEndian.setInt32(inline, 0, (int) AttributeData.ATTRIBUTE_INLINE_DATA);
        byte[][] records = {
            new byte[2],
            extents,
            inline,
            Arrays.copyOf(forkRecord(blockSize, new int[]{9}, 1), 40),
            forkRecord(-1, new int[]{9}, 1),
            // More than 8 extents: all used, and longer.
            forkRecord(9L * blockSize, new int[]{9, 4, 6, 7, 5, 11, 3, 8}, 1)
        };

        for (byte[] record : records)
        {
            Attributes attributes = new Attributes(fs)
            {
                @Override
                public List<LeafRecord> getAttributeLeafRecords(CatalogNodeId fileId, String attributeName, long nodeNumber)
                {
                    return Collections.singletonList(new LeafRecord(null, record));
                }
            };

            assertThrows(IOException.class, () -> attributes.getAttribute(file.getCatalogFile().getFileId(), "damaged"));
        }
    }

    /**
     * Damages the record of the large attribute: its size becomes 2 GiB, and its first extent's count the one given.
     */
    private void damageRecord(int firstBlockCount) throws IOException
    {
        // Every place that holds the size, as an older node can have left the record behind.
        byte[] image = Files.readAllBytes(testFile.toPath());
        byte[] size = new byte[8];
        BigEndian.setInt64(size, 0, attribute("large").getSize());
        int records = 0;
        for (int i = 0; i < image.length - 24; i++)
        {
            if (Arrays.equals(size, Arrays.copyOfRange(image, i, i + 8)))
            {
                BigEndian.setInt64(image, i, Integer.MAX_VALUE);
                if (firstBlockCount != -1)
                {
                    BigEndian.setInt32(image, i + 20, firstBlockCount);
                }
                records++;
            }
        }
        assertTrue(records > 0);
        Files.write(testFile.toPath(), image);
    }

    private void assertDamagedExtent(AttributeData attribute, int size)
    {
        IOException failure = assertThrows(IOException.class, () -> readBytes(attribute, 0, size));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("The attribute's record has a damaged extent"));
    }
}
