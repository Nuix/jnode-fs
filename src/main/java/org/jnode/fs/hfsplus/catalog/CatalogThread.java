/*
 * $Id$
 *
 * Copyright (C) 2003-2015 JNode.org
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

import org.jnode.fs.hfsplus.HfsUnicodeString;
import org.jnode.util.BigEndian;

public class CatalogThread {

    /**
     * The size version 2.0.3 copied for every thread record, whatever the record's real length.
     *
     * @deprecated no longer used: a thread record is read to the length of its name. Kept so that code compiled against
     *     version 2.0.3 still links.
     */
    @Deprecated
    public static final int CATALOG_THREAD_SIZE = 512;

    /**
     * The most characters in an HFS+ node name.
     */
    static final int MAX_NAME_LENGTH = 255;

    /**
     * The size of the fields before the name: record type (2), reserved (2), parent ID (4), name length (2).
     */
    private static final int NAME_OFFSET = 10;

    /**
     * The catalog thread record type. Can be a file or a folder.
     */
    private int recordType;

    /**
     * the catalog node id of the parent folder of the file or folder referenced
     * by the thread record.
     */
    private CatalogNodeId parentId;

    /**
     * the name of the file or folder reference by the thread record.
     */
    private HfsUnicodeString nodeName;

    /**
     * Create catalog thread from existing data.
     *
     * @param src byte array contains catalog thread data. A thread record on disk holds only as many name characters
     *            as its name has: from 10 bytes to 520 (a name of 255 characters).
     * @throws IllegalArgumentException if the data is too short for the fields, or its name length is over
     *            255 or runs past the end of the data: a damaged record.
     */
    public CatalogThread(final byte[] src) {
        if (src.length < NAME_OFFSET) {
            throw new IllegalArgumentException("Catalog thread record too short: " + src.length + " bytes");
        }
        int nameLength = BigEndian.getUInt16(src, NAME_OFFSET - 2);
        if (nameLength > MAX_NAME_LENGTH || NAME_OFFSET + nameLength * 2 > src.length) {
            throw new IllegalArgumentException("Catalog thread record name length " + nameLength +
                " does not fit its " + src.length + " bytes");
        }
        recordType = BigEndian.getInt16(src, 0);
        parentId = new CatalogNodeId(src, 4);
        nodeName = new HfsUnicodeString(src, NAME_OFFSET - 2);
    }

    /**
     * Create a new catalog thread.
     *
     * @param type   catalog thread record type.
     * @param parent {@link CatalogNodeId} of the file or folder reference by
     *               the tread record.
     * @param name   {@link HfsUnicodeString} represent the name of the file or
     *               folder reference by the tread record.
     */
    public CatalogThread(int type, CatalogNodeId parent, HfsUnicodeString name) {
        this.recordType = type;
        this.parentId = parent;
        this.nodeName = name;
    }

    /**
     * @return the CNID of the folder that holds the file or folder the thread record refers to.
     */
    public CatalogNodeId getParentId() {
        return parentId;
    }

    /**
     * @return the name of the file or folder the thread record refers to.
     */
    public HfsUnicodeString getNodeName() {
        return nodeName;
    }

    /**
     * @return the thread encoded as data
     */
    public byte[] getBytes() {
        byte[] data = new byte[512];
        BigEndian.setInt16(data, 0, recordType);
        BigEndian.setInt32(data, 4, (int) parentId.getId());
        System.arraycopy(parentId.getBytes(), 0, data, 4, 4);
        System.arraycopy(nodeName.getBytes(), 0, data, 8, nodeName.getBytes().length);
        return data;
    }

}
