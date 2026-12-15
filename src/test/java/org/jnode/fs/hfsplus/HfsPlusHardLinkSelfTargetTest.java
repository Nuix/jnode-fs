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
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.assertFailsNaming;

/**
 * A record with the link's own CNID is never taken as the link's target: on a damaged volume, the inode in the private
 * data directory is named and numbered after the link (iNode28, CNID 28, like arrest.txt) and the link points at it.
 */
public class HfsPlusHardLinkSelfTargetTest
{
    /** The offset of the Finder file type in a file record. */
    private static final int FILE_TYPE_OFFSET = 48;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testLinkWhoseTargetHasTheLinksCnidFails() throws Exception
    {
        File testFile = linkToItsOwnCnid().save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFile link = link(device);

            assertFailsNaming(link, "iNode28", "arrest.txt");
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testUntypedLinkWhoseTargetHasTheLinksCnidReadsItsOwnData() throws Exception
    {
        File testFile = linkToItsOwnCnid()
            .setRecordField("arrest.txt", CatalogFile.RECORD_TYPE_FILE, FILE_TYPE_OFFSET, 0)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFile link = link(device);

            assertThat(link.getHardLinkFile(), is(nullValue()));
            assertThat(link.getLength(), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    private static HfsPlusImageEditor linkToItsOwnCnid() throws Exception
    {
        return HfsPlusImageEditor.open(FILES_IMAGE)
            .renameAll("iNode27", "iNode28")
            .setRecordField("iNode28", CatalogFile.RECORD_TYPE_FILE, HfsPlusImageEditor.ID_OFFSET, 28)
            .setRecordField("arrest.txt", CatalogFile.RECORD_TYPE_FILE, HfsPlusImageEditor.SPECIAL_OFFSET, 28);
    }

    private HfsPlusFile link(FileDevice device) throws Exception
    {
        HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
        return (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile();
    }
}
