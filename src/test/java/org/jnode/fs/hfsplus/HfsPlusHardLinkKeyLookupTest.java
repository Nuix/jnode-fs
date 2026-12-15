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
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;

/**
 * A hard link whose target the private directory's listing misses, or lists as an entry of the wrong kind, while the
 * catalog still holds the target's record: the lookup by key in the private directory finds it.
 *
 * <p>No image is known whose listing differs from what the lookup by key finds (both read the same records), so the
 * file system here changes the private directory's answer to the lookup by name only (see
 * {@link ListingOverrideFileSystem}). The target's thread record is moved away in the image, so the lookup by CNID
 * cannot be what finds it.</p>
 */
public class HfsPlusHardLinkKeyLookupTest
{
    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testFileHardLinkReadsINodeFoundByKey() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).moveThreadRecord(27, 0x7fff0001L).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = new ListingOverrideFileSystem(device, fss).override("iNode27", null);
            FSDirectory root = fs.getRootEntry().getDirectory();
            assertThat(fs.getPrivateDataDirectory().getEntry("iNode27"), is(nullValue()));

            HfsPlusFile link = (HfsPlusFile) root.getEntry("arrest.txt").getFile();
            assertThat(link.getLength(), is(1933L));
            HfsPlusFile inode = link.getHardLinkFile();
            assertThat(inode.getCatalogFile().getFileId().getId(), is(27L));
            assertThat(inode.getEntry().getParent(), is(sameInstance(fs.getPrivateDataDirectory())));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testFileHardLinkSkipsAListedFolderAndReadsINodeFoundByKey() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).moveThreadRecord(27, 0x7fff0001L).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            ListingOverrideFileSystem fs = new ListingOverrideFileSystem(device, fss);
            FSDirectory root = fs.getRootEntry().getDirectory();
            fs.override("iNode27", (HfsPlusEntry) root.getEntry(".fseventsd"));

            assertThat(root.getEntry("arrest.txt").getFile().getLength(), is(1933L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testDirectoryHardLinkListsTargetFoundByKey() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).moveThreadRecord(25, 0x7fff0001L).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = new ListingOverrideFileSystem(device, fss).override("dir_25", null);
            FSDirectory root = fs.getRootEntry().getDirectory();
            assertThat(fs.getPrivateDirectoryDataDirectory().getEntry("dir_25"), is(nullValue()));

            FSDirectory clone = root.getEntry("dir1").getDirectory().getEntry("clone").getDirectory();
            assertThat(clone.getEntry("file.txt").getFile().getLength(), is(38L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testDirectoryHardLinkSkipsAListedFileAndListsTargetFoundByKey() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).moveThreadRecord(25, 0x7fff0001L).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            ListingOverrideFileSystem fs = new ListingOverrideFileSystem(device, fss);
            FSDirectory root = fs.getRootEntry().getDirectory();
            fs.override("dir_25", (HfsPlusEntry) root.getEntry(".DS_Store"));

            FSDirectory clone = root.getEntry("dir2").getDirectory().getEntry("clone").getDirectory();
            assertThat(clone.getEntry("file.txt").getFile().getLength(), is(38L));
        }
        finally
        {
            testFile.delete();
        }
    }
}
