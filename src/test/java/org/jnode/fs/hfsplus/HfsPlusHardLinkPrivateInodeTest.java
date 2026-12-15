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
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * A file keyed in the private data directory is an inode, not a link, whatever its name and type: it is not looked
 * up, logs no warning and reads its own data. The tests isolate that rule from the check on the name
 * ({@code iNode} followed by the file's own CNID): the inode's CNID is changed, so its name no longer matches, and in
 * the second test it is also typed {@code hlnk}/{@code hfs+}. Its link reference number is then its link count, which
 * names no inode, so a lookup would fail with a warning.
 */
public class HfsPlusHardLinkPrivateInodeTest
{
    private static final int FILE_TYPE_OFFSET = 48;
    private static final int FILE_CREATOR_OFFSET = 52;
    private static final long OTHER_CNID = 9999;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testFlaggedInodeWithAnotherCnidInThePrivateDirectoryIsNotLookedUp() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordField("iNode27", CatalogFile.RECORD_TYPE_FILE, HfsPlusImageEditor.ID_OFFSET, OTHER_CNID)
            .save();
        assertIsAnInode(testFile);
    }

    @Test
    public void testInodeTypedAsALinkInThePrivateDirectoryIsNotLookedUp() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordField("iNode27", CatalogFile.RECORD_TYPE_FILE, HfsPlusImageEditor.ID_OFFSET, OTHER_CNID)
            .setRecordField("iNode27", CatalogFile.RECORD_TYPE_FILE, FILE_TYPE_OFFSET, CatalogFile.HARDLINK_FILE_TYPE)
            .setRecordField("iNode27", CatalogFile.RECORD_TYPE_FILE, FILE_CREATOR_OFFSET,
                CatalogFile.HARDLINK_FILE_CREATOR)
            .save();
        assertIsAnInode(testFile);
    }

    private void assertIsAnInode(File testFile) throws Exception
    {
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            HfsPlusFile inode = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry(PRIVATE_DATA).getDirectory()
                .getEntry("iNode27").getFile();

            assertThat(inode.getHardLinkFile(), is(nullValue()));
            assertThat(inode.isHardLinkTargetUnresolved(), is(false));
            assertThat(inode.isHardLinked(), is(false));
            assertThat(inode.getLength(), is(1933L));
            assertThat(errors.linesContaining("WARN"), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }
}
