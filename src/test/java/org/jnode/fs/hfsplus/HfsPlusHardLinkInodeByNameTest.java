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
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * An inode reached outside the known private data directory (decided 2026-12-15, BD14): a flagged file, not typed as
 * a hard link file, whose name is exactly {@code iNode} followed by its own CNID is the inode itself, not a link whose
 * Finder info is damaged. It is not looked up, logs no warning, and is not unresolved. Such an inode is reached when
 * the private data directory is renamed, or its folder record carries another CNID: the link finds the inode by
 * CNID, and a caller can make a new {@link HfsPlusFile} from the inode's entry, or list the renamed directory.
 *
 * <p>An inode returned by {@link HfsPlusFile#getHardLinkFile()} is never looked up again, whatever its name or type:
 * the last test types the inode as a hard link file, which would otherwise be looked up as a link.</p>
 */
public class HfsPlusHardLinkInodeByNameTest
{
    private static final String RENAMED = "\u0000\u0000\u0000\u0000HFS+ Private Dat4";
    private static final int FILE_TYPE_OFFSET = 48;
    private static final int FILE_CREATOR_OFFSET = 52;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testInodeInARenamedPrivateDirectoryIsTheInode() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).renameAll(PRIVATE_DATA, RENAMED).save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            FSDirectory root = mount(device).getRootEntry().getDirectory();

            assertIsTheInode((HfsPlusFile) root.getEntry(RENAMED).getDirectory().getEntry("iNode27").getFile());
            assertIsTheInode(inodeReachedThroughItsEntry((HfsPlusFile) root.getEntry("arrest.txt").getFile()));
            assertThat(errors.linesContaining("WARN", "has the hard link flag"), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testInodeWhosePrivateDirectoryHasAnotherCnidIsTheInode() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordField(PRIVATE_DATA, CatalogFolder.RECORD_TYPE_FOLDER, HfsPlusImageEditor.ID_OFFSET, 0x7fff0000L)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            FSDirectory root = mount(device).getRootEntry().getDirectory();

            assertIsTheInode(inodeReachedThroughItsEntry((HfsPlusFile) root.getEntry("arrest.txt").getFile()));
            assertThat(errors.linesContaining("WARN", "has the hard link flag"), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testInodeReturnedForALinkIsNotLookedUpEvenIfTypedAsALink() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .renameAll(PRIVATE_DATA, RENAMED)
            .setRecordField("iNode27", CatalogFile.RECORD_TYPE_FILE, FILE_TYPE_OFFSET, CatalogFile.HARDLINK_FILE_TYPE)
            .setRecordField("iNode27", CatalogFile.RECORD_TYPE_FILE, FILE_CREATOR_OFFSET,
                CatalogFile.HARDLINK_FILE_CREATOR)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            HfsPlusFile link = (HfsPlusFile) mount(device).getRootEntry().getDirectory().getEntry("arrest.txt")
                .getFile();
            HfsPlusFile inode = link.getHardLinkFile();

            assertThat(inode, is(notNullValue()));
            assertThat(link.getLength(), is(1933L));
            assertThat(inode.getHardLinkFile(), is(nullValue()));
            assertThat(inode.isHardLinkTargetUnresolved(), is(false));
            assertThat(inode.isHardLinked(), is(false));
            assertThat(errors.linesContaining("WARN"), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    /**
     * @return a new {@link HfsPlusFile} made from the entry of the inode that the link finds (by CNID).
     */
    private static HfsPlusFile inodeReachedThroughItsEntry(HfsPlusFile link) throws Exception
    {
        HfsPlusFile inode = link.getHardLinkFile();
        assertThat(inode, is(notNullValue()));
        assertThat(inode.isHardLinkTargetUnresolved(), is(false));
        return (HfsPlusFile) inode.getEntry().getFile();
    }

    private static void assertIsTheInode(HfsPlusFile inode) throws Exception
    {
        assertThat(inode.getEntry().getName(), is("iNode27"));
        assertThat(inode.isHardLinkTargetUnresolved(), is(false));
        assertThat(inode.isHardLinked(), is(false));
        assertThat(inode.getHardLinkFile(), is(nullValue()));
        assertThat(inode.getLength(), is(1933L));
    }

    private HfsPlusFileSystem mount(FileDevice device) throws Exception
    {
        return fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
    }
}
