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

import java.util.function.Consumer;
import org.jnode.util.BigEndian;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/**
 * Edits of whole catalog B-tree nodes in an expanded HFS+ image, for {@link HfsPlusImageEditor#edit(Consumer)}.
 *
 * <p>A node is found from the volume header: the catalog file's first extent, and the node size in the catalog's
 * header node. Only nodes inside the first extent can be edited, which holds the whole catalog of the test images.
 * The copies of the node in the journal are not edited.</p>
 */
final class CatalogNodeEdits
{
    private static final int VOLUME_HEADER = 1024;
    private static final int BLOCK_SIZE = VOLUME_HEADER + 40;
    private static final int CATALOG_FIRST_EXTENT = VOLUME_HEADER + 0x110 + 16;
    private static final int HEADER_NODE_SIZE = 14 + 18;

    private CatalogNodeEdits()
    {
    }

    /**
     * Points the first record of a node at an offset past the end of the node, so that parsing the node fails.
     */
    static Consumer<byte[]> breakFirstRecordOffset(long node)
    {
        return image -> {
            int start = nodeStart(image, node);
            BigEndian.setInt16(image, start + nodeSize(image) - 2, 0xfff0);
        };
    }

    /**
     * Points every record of an index node at another node, for example back at the node itself.
     */
    static Consumer<byte[]> pointIndexRecordsAt(long node, long target)
    {
        return image -> {
            int start = nodeStart(image, node);
            int nodeSize = nodeSize(image);
            assertThat("an index node", image[start + 8], is((byte) 0));
            int records = BigEndian.getUInt16(image, start + 10);
            for (int i = 0; i < records; i++)
            {
                int recordOffset = start + BigEndian.getUInt16(image, start + nodeSize - (i + 1) * 2);
                int keyLength = BigEndian.getUInt16(image, recordOffset);
                BigEndian.setInt32(image, recordOffset + 2 + keyLength, (int) target);
            }
        };
    }

    /**
     * Sets the kind of a node (offset 8 of its descriptor): -1 leaf, 0 index, 1 header, 2 map.
     */
    static Consumer<byte[]> setNodeKind(long node, int kind)
    {
        return image -> image[nodeStart(image, node) + 8] = (byte) kind;
    }

    /**
     * Sets a node's record count (offset 10 of its descriptor) to zero.
     */
    static Consumer<byte[]> clearRecordCount(long node)
    {
        return image -> BigEndian.setInt16(image, nodeStart(image, node) + 10, 0);
    }

    /**
     * Sets a node's record count (offset 10 of its descriptor).
     */
    static Consumer<byte[]> setRecordCount(long node, int count)
    {
        return image -> BigEndian.setInt16(image, nodeStart(image, node) + 10, count);
    }

    /**
     * Shortens the last record of a node by moving the node's free space offset back by some bytes.
     */
    static Consumer<byte[]> shortenLastRecord(long node, int bytes)
    {
        return image -> {
            int start = nodeStart(image, node);
            int records = BigEndian.getUInt16(image, start + 10);
            int freeSpaceSlot = start + nodeSize(image) - (records + 1) * 2;
            BigEndian.setInt16(image, freeSpaceSlot, BigEndian.getUInt16(image, freeSpaceSlot) - bytes);
        };
    }

    /**
     * Sets the parent ID in the key of the first record of an index node.
     */
    static Consumer<byte[]> setFirstIndexKeyParent(long node, long parent)
    {
        return image -> {
            int start = nodeStart(image, node);
            assertThat("an index node", image[start + 8], is((byte) 0));
            int recordOffset = start + BigEndian.getUInt16(image, start + nodeSize(image) - 2);
            BigEndian.setInt32(image, recordOffset + 2, (int) parent);
        };
    }

    private static int nodeStart(byte[] image, long node)
    {
        int blockSize = (int) BigEndian.getUInt32(image, BLOCK_SIZE);
        int catalogStart = (int) BigEndian.getUInt32(image, CATALOG_FIRST_EXTENT) * blockSize;
        int blockCount = (int) BigEndian.getUInt32(image, CATALOG_FIRST_EXTENT + 4);
        int nodeSize = BigEndian.getUInt16(image, catalogStart + HEADER_NODE_SIZE);
        assertThat("node in the first extent", (node + 1) * nodeSize <= (long) blockCount * blockSize, is(true));
        return catalogStart + (int) node * nodeSize;
    }

    private static int nodeSize(byte[] image)
    {
        return BigEndian.getUInt16(image, nodeStart(image, 0) + HEADER_NODE_SIZE);
    }
}
