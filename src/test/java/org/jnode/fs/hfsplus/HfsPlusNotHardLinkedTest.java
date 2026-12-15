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
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.junit.Assert.assertThrows;

/**
 * Files and directories that are not hard links: a directory link placeholder whose hard-link-chain flag is cleared
 * (as in version 2.0.3: "Folder is not hard linked", or {@code null} on a volume without a private directory data
 * directory), an ordinary folder (changed in 2.0.4: it returns itself, where 2.0.3 threw "Folder is not hard linked"),
 * and an ordinary file (changed in 2.0.4: {@link HfsPlusFile#getHardLinkFile()} returns {@code null}, where 2.0.3
 * threw "File is not hard linked"). A file link typed {@code hlnk}/{@code hfs+} without the flag is a link written
 * before macOS 10.5: see {@link HfsPlusHardLinkPre105Test}.
 */
public class HfsPlusNotHardLinkedTest
{
    /** The offset of the flags in a file record; the 32 bits written there also cover the zero reserved field. */
    private static final int FLAGS_OFFSET = 2;
    private static final String PRIVATE_DIRECTORY_DATA = ".HFS+ Private Directory Data\r";

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testDirectoryLinkPlaceholderWithoutTheFlagListsAsEmpty() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .setRecordField("clone", CatalogFile.RECORD_TYPE_FILE, FLAGS_OFFSET, 0)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            FSDirectory root = mount(device).getRootEntry().getDirectory();
            HfsPlusDirectory clone = (HfsPlusDirectory) root.getEntry("dir1").getDirectory().getEntry("clone")
                .getDirectory();

            IllegalStateException failure = assertThrows(IllegalStateException.class, clone::getHardLinkFolder);
            assertThat(failure.getMessage(), is("Folder is not hard linked"));
            assertThat(clone.iterator().hasNext(), is(false));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testDirectoryLinkPlaceholderWithoutTheFlagOrAPrivateDirectoryIsNull() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .setRecordField("clone", CatalogFile.RECORD_TYPE_FILE, FLAGS_OFFSET, 0)
            .renameAll(PRIVATE_DIRECTORY_DATA, ".HFS+ Private Directory Dat4\r")
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat(fs.getPrivateDirectoryDataDirectory(), is(nullValue()));
            HfsPlusDirectory clone = (HfsPlusDirectory) fs.getRootEntry().getDirectory().getEntry("dir1")
                .getDirectory().getEntry("clone").getDirectory();

            assertThat("as in version 2.0.3", clone.getHardLinkFolder(), is(nullValue()));
            assertThat(clone.iterator().hasNext(), is(false));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testOrdinaryFolderIsItsOwnHardLinkFolder() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusDirectory dir1 = (HfsPlusDirectory) mount(device).getRootEntry().getDirectory().getEntry("dir1")
                .getDirectory();

            assertThat(dir1.getHardLinkFolder().getFolderId().getId(), is(dir1.getFolderId().getId()));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testOrdinaryFileIsNotHardLinked() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFile file = (HfsPlusFile) mount(device).getRootEntry().getDirectory().getEntry(".DS_Store")
                .getFile();

            assertThat(file.getHardLinkFile(), is(nullValue()));
            assertThat(file.isHardLinked(), is(false));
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
