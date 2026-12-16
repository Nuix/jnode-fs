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

import java.io.File;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.HfsPlusFileSystemType;
import org.jnode.fs.hfsplus.HfsUnicodeString;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

/**
 * {@link Catalog#getRecord(CatalogNodeId, HfsUnicodeString)} for a name with a NUL character, which HFS+ sorts after
 * every other character (TN1150), on a real volume whose root folder's 304 records span many leaf nodes of a
 * two-level catalog B-tree (see {@code SOURCE.md}): {@code "\0\0\0\0HFS+ Private Data"} is the root folder's last
 * record, in a later leaf node than the one a descent in Java string order reaches.
 */
public class CatalogNulNameTest
{
    private static final String PRIVATE_DATA = "\u0000\u0000\u0000\u0000HFS+ Private Data";

    private File testFile;
    private FileDevice device;
    private Catalog catalog;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = FileSystemTestUtils.getTestFile("org/jnode/fs/hfsplus/multi-leaf-root.dmg");
        device = new FileDevice(testFile, "r");
        HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
        catalog = fs.getCatalog();
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testTheImageCatalogIsTwoLevelsDeep()
    {
        assertThat(catalog.getBTHeaderRecord().getTreeDepth(), is(2));
        assertThat(catalog.getBTHeaderRecord().getLeafRecords(), is(612L));
    }

    @Test
    public void testNameWithNulInTheLastLeafNodeOfItsParentIsFound() throws Exception
    {
        LeafRecord record = catalog.getRecord(CatalogNodeId.HFSPLUS_ROOT_CNID, new HfsUnicodeString(PRIVATE_DATA));

        assertThat(record, is(notNullValue()));
        assertThat(record.getType(), is(CatalogFolder.RECORD_TYPE_FOLDER));
        assertThat(new CatalogFolder(record.getData()).getFolderId().getId(), is(16L));
    }

    @Test
    public void testNameWithoutNulIsFound() throws Exception
    {
        LeafRecord record = catalog.getRecord(CatalogNodeId.HFSPLUS_ROOT_CNID, new HfsUnicodeString("afile77.txt"));

        assertThat(record, is(notNullValue()));
    }

    @Test
    public void testNameWithNulThatIsNotThereIsNull() throws Exception
    {
        assertThat(catalog.getRecord(CatalogNodeId.HFSPLUS_ROOT_CNID,
            new HfsUnicodeString("\u0000\u0000\u0000\u0000HFS+ Private Dat4")), is(nullValue()));
    }
}
