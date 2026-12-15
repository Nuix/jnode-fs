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
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.assertFailsNaming;
import static org.junit.Assert.assertThrows;

/**
 * The lookup of a hard link's target by CNID takes only a record named {@code iNode<n>} (a file) or {@code dir_<n>}
 * (a folder). On volumes older than macOS 10.5 the link reference number need not be a CNID, and the record with that
 * CNID can be any file or folder: the link must then fail, never read that record's data.
 *
 * <p>Each test points a link's reference number ({@code permissions.special}) at another catalog node of a real
 * image (see {@link HfsPlusImageEditor}).</p>
 */
public class HfsPlusHardLinkCnidGuardTest
{
    /** The CNID of .DS_Store in hard-linked-files.dmg, a file of 6148 bytes. */
    private static final long DS_STORE_CNID = 23;

    /** The CNID of the private data directory in hard-linked-files.dmg. */
    private static final long PRIVATE_DATA_CNID = 18;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testLinkToAnotherFileIsNotRead() throws Exception
    {
        File testFile = imageWithLinkTo(DS_STORE_CNID);
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            FSDirectory root = mount(device).getRootEntry().getDirectory();
            HfsPlusFile dsStore = (HfsPlusFile) root.getEntry(".DS_Store").getFile();
            assertThat(dsStore.getCatalogFile().getFileId().getId(), is(DS_STORE_CNID));

            assertFailsNaming((HfsPlusFile) root.getEntry("arrest.txt").getFile(), "iNode" + DS_STORE_CNID,
                "arrest.txt");

            // The other link to the same inode is untouched and still reads.
            assertThat(root.getEntry("diapers.txt").getFile().getLength(), is(1933L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testLinkToItselfIsNotRead() throws Exception
    {
        File testFile = imageWithLinkTo(28);
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFile link = (HfsPlusFile) mount(device).getRootEntry().getDirectory().getEntry("arrest.txt")
                .getFile();
            assertThat(link.getCatalogFile().getFileId().getId(), is(28L));

            assertFailsNaming(link, "iNode28", "arrest.txt");
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testLinkToAFolderIsNotRead() throws Exception
    {
        File testFile = imageWithLinkTo(PRIVATE_DATA_CNID);
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFile link = (HfsPlusFile) mount(device).getRootEntry().getDirectory().getEntry("arrest.txt")
                .getFile();

            IllegalStateException failure = assertThrows(IllegalStateException.class, link::isHardLinked);
            assertThat(failure.getMessage(), containsString("iNode" + PRIVATE_DATA_CNID));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testINodeReachedWithoutItsParentReadsItsOwnData() throws Exception
    {
        // As the engine does for some files: an entry built from the catalog record, with no parent directory.
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            LeafRecord record = fs.getCatalog().getRecord(new CatalogNodeId(18), new HfsUnicodeString("iNode27"));
            HfsPlusFile inode = new HfsPlusFile(new HfsPlusEntry(fs, null, "iNode27", record));

            assertThat(inode.isHardLinked(), is(false));
            assertThat(inode.getLength(), is(1933L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testDirectoryTargetReachedWithoutItsParentListsItself() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            LeafRecord record = fs.getCatalog().getRecord(new CatalogNodeId(19), new HfsUnicodeString("dir_25"));
            HfsPlusDirectory target = new HfsPlusEntry(fs, null, "dir_25", record).getDirectory();

            assertThat(target.getHardLinkFolder().getFolderId().getId(), is(25L));
            assertThat(target.getEntry("file.txt").getFile().getLength(), is(38L));
        }
        finally
        {
            testFile.delete();
        }
    }

    private static File imageWithLinkTo(long cnid) throws Exception
    {
        return HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordField("arrest.txt", CatalogFile.RECORD_TYPE_FILE, HfsPlusImageEditor.SPECIAL_OFFSET, cnid)
            .save();
    }

    private HfsPlusFileSystem mount(FileDevice device) throws Exception
    {
        HfsPlusFileSystemType type = fss.getFileSystemType(HfsPlusFileSystemType.ID);
        return type.create(device, true);
    }
}
