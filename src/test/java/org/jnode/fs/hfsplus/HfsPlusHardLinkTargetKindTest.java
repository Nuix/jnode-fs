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
import org.jnode.fs.FSDirectory;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.assertFailsNaming;

/**
 * A hard link's target is used only if it is of the right kind, and an inode found for a link is never itself taken
 * as a link (see {@link HfsPlusImageEditor} for how the images are damaged).
 */
public class HfsPlusHardLinkTargetKindTest
{
    /** The offset of the Finder file type in a file record; the creator follows it. */
    private static final int FILE_TYPE_OFFSET = 48;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testListedFolderNamedLikeTheINodeIsNotRead() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordType("iNode27", CatalogFile.RECORD_TYPE_FILE, CatalogFolder.RECORD_TYPE_FOLDER)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFile link = (HfsPlusFile) mount(device).getRootEntry().getDirectory().getEntry("arrest.txt")
                .getFile();

            assertFailsNaming(link, "iNode27", "arrest.txt");
            MissingHardLinkTargetException failure = HfsPlusMissingHardLinkTargetTest.failureOf(link);
            assertThat(failure.getMessage(), containsString("the entry listed in the private data directory is not a file"));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testINodeThatLooksLikeALinkToItselfReadsItsOwnData() throws Exception
    {
        // The inode, found by CNID, is typed and flagged as a link whose reference number is its own CNID.
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .renameAll(PRIVATE_DATA, "\u0000\u0000\u0000\u0000HFS+ Private Dat4")
            .setRecordField("iNode27", CatalogFile.RECORD_TYPE_FILE, FILE_TYPE_OFFSET, CatalogFile.HARDLINK_FILE_TYPE)
            .setRecordField("iNode27", CatalogFile.RECORD_TYPE_FILE, FILE_TYPE_OFFSET + 4,
                CatalogFile.HARDLINK_FILE_CREATOR)
            .setRecordField("iNode27", CatalogFile.RECORD_TYPE_FILE, HfsPlusImageEditor.SPECIAL_OFFSET, 27)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            FSDirectory root = mount(device).getRootEntry().getDirectory();
            HfsPlusFile link = (HfsPlusFile) root.getEntry("arrest.txt").getFile();

            assertThat(link.getLength(), is(1933L));
            HfsPlusFile inode = link.getHardLinkFile();
            assertThat((inode.getCatalogFile().getFlags() & CatalogFile.FLAGS_HARDLINK_CHAIN) != 0, is(true));
            assertThat(inode.getCatalogFile().getPermissions().getSpecial(), is(27L));
            assertThat(inode.isHardLinked(), is(false));
        }
        finally
        {
            testFile.delete();
        }
    }

    private HfsPlusFileSystem mount(FileDevice device) throws Exception
    {
        HfsPlusFileSystemType type = fss.getFileSystemType(HfsPlusFileSystemType.ID);
        return type.create(device, true);
    }
}
