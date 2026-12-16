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
import java.nio.ByteBuffer;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.hfsplus.catalog.CatalogKey;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;

/**
 * Entries made from a catalog record without their parent entry, as the engine makes some: whether such an entry is in
 * a private directory is decided by its catalog key, so a link is still resolved and a target still reads itself.
 * (The parentless inode and the parentless {@code dir_<n>} are in {@link HfsPlusHardLinkCnidGuardTest} and
 * {@link HfsPlusHardLinkUntypedOnceTest}.)
 */
public class HfsPlusHardLinkParentlessEntryTest
{
    private static final CatalogNodeId PRIVATE_DIRECTORY_DATA_CNID = new CatalogNodeId(19);

    /** The offset of the flags in a file or folder record. */
    private static final int FLAGS_OFFSET = 2;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testUntypedLinkReachedWithoutItsParentReadsItsINode() throws Exception
    {
        // Version 2.0.3 looked an untyped link up whether or not its parent entry was known.
        File testFile = HfsPlusHardLinkDamagedTypeTest.untypedLink().save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            HfsPlusFile link = new HfsPlusFile(parentless(fs, new CatalogNodeId(2), "arrest.txt"));

            assertThat(link.getHardLinkFile(), is(notNullValue()));
            ByteBuffer content = ByteBuffer.allocate((int) link.getLength());
            link.read(0, content);
            assertThat(content.capacity(), is(1933));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testDirectoryLinkReachedWithoutItsParentListsItsTarget() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            HfsPlusDirectory link = new HfsPlusDirectory(parentless(fs, new CatalogNodeId(23), "clone"));

            assertThat(link.getHardLinkFolder().getFolderId().getId(), is(25L));
            assertThat(link.getEntry("file.txt").getFile().getLength(), is(38L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testUnflaggedFileRecordKeyedInThePrivateDirectoryDataDirectoryIsNotALink() throws Exception
    {
        // No image holds a file record in the private directory data directory, so the directory link's record is
        // taken, its flag cleared, and keyed there; without its parent entry only the key says where it is.
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            byte[] data = fs.getCatalog().getRecord(new CatalogNodeId(23), new HfsUnicodeString("clone")).getData()
                .clone();
            data[FLAGS_OFFSET + 1] &= (byte) ~CatalogFile.FLAGS_HARDLINK_CHAIN;
            LeafRecord record = new LeafRecord(
                new CatalogKey(PRIVATE_DIRECTORY_DATA_CNID, new HfsUnicodeString("clone")), data);
            HfsPlusDirectory directory = new HfsPlusDirectory(new HfsPlusEntry(fs, null, "clone", record));

            CatalogFolder folder = directory.getHardLinkFolder();
            assertThat(folder, is(sameInstance(directory.getHardLinkFolder())));
            assertThat(folder.getFolderId().getId(), is(new CatalogFile(data).getFileId().getId()));
        }
        finally
        {
            testFile.delete();
        }
    }

    private static HfsPlusEntry parentless(HfsPlusFileSystem fs, CatalogNodeId parent, String name) throws Exception
    {
        LeafRecord record = fs.getCatalog().getRecord(parent, new HfsUnicodeString(name));
        return new HfsPlusEntry(fs, null, name, record);
    }

    private HfsPlusFileSystem mount(FileDevice device) throws Exception
    {
        HfsPlusFileSystemType type = fss.getFileSystemType(HfsPlusFileSystemType.ID);
        return type.create(device, true);
    }
}
