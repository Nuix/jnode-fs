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
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.assertFailsNaming;
import static org.junit.Assert.assertThrows;

/**
 * Each check of the lookup by CNID rejects a record that is not the hard link's target: a thread record of the wrong
 * kind or with a damaged name, a record of the wrong kind, a record with another CNID, a name that is not
 * {@code iNode<n>} or {@code dir_<n>}.
 *
 * <p>In most tests the private directory is renamed, so neither its listing nor the lookup by key finds the target,
 * and the lookup by CNID is the only one left (see {@link HfsPlusImageEditor}); the private directory is then not
 * known, so the lookup by CNID does not check the thread record's parent. A truncated record is rejected by all three
 * lookups.</p>
 */
public class HfsPlusHardLinkRecordGuardTest
{
    private static final String PRIVATE_DIRECTORY_DATA = ".HFS+ Private Directory Data\r";
    private static final long NOWHERE = 0x7fff0000L;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testINodeWithAnotherCnidIsNotRead() throws Exception
    {
        assertFileLinkFails(files().setRecordField("iNode27", CatalogFile.RECORD_TYPE_FILE,
            HfsPlusImageEditor.ID_OFFSET, NOWHERE + 2));
    }

    @Test
    public void testINodeThatIsAFolderRecordIsNotRead() throws Exception
    {
        assertFileLinkFails(files().setRecordType("iNode27", CatalogFile.RECORD_TYPE_FILE,
            CatalogFolder.RECORD_TYPE_FOLDER));
    }

    @Test
    public void testINodeWithAFolderThreadRecordIsNotRead() throws Exception
    {
        assertFileLinkFails(files().setThreadRecordShort(27, 0, CatalogFolder.RECORD_TYPE_FOLDER_THREAD));
    }

    @Test
    public void testINodeWithADamagedThreadRecordNameIsNotRead() throws Exception
    {
        assertFileLinkFails(files().setThreadRecordShort(27, 8, 256));
    }

    @Test
    public void testDirectoryWithAnotherCnidIsNotListed() throws Exception
    {
        assertDirectoryLinkFails(directories().setRecordField("dir_25", CatalogFolder.RECORD_TYPE_FOLDER,
            HfsPlusImageEditor.ID_OFFSET, NOWHERE + 2), "dir_25");
    }

    @Test
    public void testDirectoryThatIsAFileRecordIsNotListed() throws Exception
    {
        assertDirectoryLinkFails(directories().setRecordType("dir_25", CatalogFolder.RECORD_TYPE_FOLDER,
            CatalogFile.RECORD_TYPE_FILE), "dir_25");
    }

    @Test
    public void testDirectoryWithAFileThreadRecordIsNotListed() throws Exception
    {
        assertDirectoryLinkFails(directories().setThreadRecordShort(25, 0, CatalogFile.RECORD_TYPE_FILE_THREAD),
            "dir_25");
    }

    @Test
    public void testLinkToAnotherFolderIsNotListed() throws Exception
    {
        // The link's reference number points at dir1 (CNID 23), whose thread record names it dir1, not dir_23.
        assertDirectoryLinkFails(directories().setRecordField("clone", CatalogFile.RECORD_TYPE_FILE,
            HfsPlusImageEditor.SPECIAL_OFFSET, 23), "dir_23");
    }

    @Test
    public void testTruncatedDirectoryRecordIsNotListed() throws Exception
    {
        // dir_25 is the last record of its leaf node: its record ends 8 bytes short of a whole folder record.
        assertDirectoryLinkFails(HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .edit(CatalogNodeEdits.shortenLastRecord(2, 8)), "dir_25");
    }

    private static HfsPlusImageEditor files() throws Exception
    {
        return HfsPlusImageEditor.open(FILES_IMAGE)
            .renameAll(PRIVATE_DATA, "\u0000\u0000\u0000\u0000HFS+ Private Dat4");
    }

    private static HfsPlusImageEditor directories() throws Exception
    {
        return HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .renameAll(PRIVATE_DIRECTORY_DATA, ".HFS+ Private Directory Dat4\r");
    }

    private void assertFileLinkFails(HfsPlusImageEditor editor) throws Exception
    {
        File testFile = editor.save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            FSDirectory root = mount(device).getRootEntry().getDirectory();
            assertFailsNaming((HfsPlusFile) root.getEntry("arrest.txt").getFile(), "iNode27", "arrest.txt");
        }
        finally
        {
            testFile.delete();
        }
    }

    private void assertDirectoryLinkFails(HfsPlusImageEditor editor, String target) throws Exception
    {
        File testFile = editor.save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            FSDirectory dir1 = mount(device).getRootEntry().getDirectory().getEntry("dir1").getDirectory();
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> dir1.getEntry("clone").getDirectory().iterator());
            assertThat(failure.getMessage(), containsString(target));
            assertThat(failure.getMessage(), containsString("clone"));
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
