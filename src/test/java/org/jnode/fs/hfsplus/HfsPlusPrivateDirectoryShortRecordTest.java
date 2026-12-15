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

import java.io.File;
import java.util.Arrays;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * A root entry named like a private directory whose folder record is shorter than a whole folder record (a damaged
 * record at the end of a leaf node) is not taken as that directory: making a directory of it would fail with an
 * {@link ArrayIndexOutOfBoundsException}. Links then find their targets by CNID.
 *
 * <p>The root listing answers the name with the real private data directory's record, cut short (see
 * {@link RootOverrideFileSystem}).</p>
 */
public class HfsPlusPrivateDirectoryShortRecordTest
{
    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testShortFolderRecordIsNotThePrivateDataDirectory() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss);
            LeafRecord whole = fs.getCatalog().getRecord(new CatalogNodeId(2), new HfsUnicodeString(PRIVATE_DATA));
            assertThat(whole.getType(), is(CatalogFolder.RECORD_TYPE_FOLDER));
            LeafRecord shortRecord = new LeafRecord(whole.getKey(),
                Arrays.copyOf(whole.getData(), CatalogFolder.CATALOG_FOLDER_SIZE - 8));
            fs.substituting(PRIVATE_DATA, shortRecord);

            assertThat(fs.getPrivateDataDirectory(), is(nullValue()));
            assertThat(fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile().getLength(), is(1933L));
        }
        finally
        {
            testFile.delete();
        }
    }
}
