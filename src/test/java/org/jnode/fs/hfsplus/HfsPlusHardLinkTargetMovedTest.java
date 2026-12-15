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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FSDirectory;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.HardLinkTargets.Kind;
import org.jnode.fs.hfsplus.HardLinkTargets.KeyLookup;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.service.FileSystemService;
import org.jnode.util.BigEndian;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;

/**
 * The lookup by CNID takes a target only from the private directory, when that directory is known: a target whose
 * thread record puts it in a user folder, or in the root folder, is not taken (decided 2026-12-15). When the private
 * directory is not known, the thread record's parent is not checked.
 */
public class HfsPlusHardLinkTargetMovedTest
{
    private static final CatalogNodeId REFERENCE = new CatalogNodeId(27);

    private static final long ROOT_CNID = 2;
    private static final long PRIVATE_DATA_CNID = 18;
    private static final long FSEVENTSD_CNID = 21;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testTargetMovedToAUserFolderIsMissing() throws Exception
    {
        // .fseventsd is in the root folder, but its name is not the private directory's.
        assertMovedTargetIsMissing(FSEVENTSD_CNID, ".fseventsd");
    }

    @Test
    public void testTargetMovedToTheRootFolderIsMissing() throws Exception
    {
        // The root folder's own parent is not the root folder.
        assertMovedTargetIsMissing(ROOT_CNID, null);
    }

    /**
     * Moves iNode27 to another folder: its key and its thread record name the folder as its parent. The image's
     * catalog is one leaf node, searched record by record, so the moved key is still found.
     *
     * @param folderName the folder's name in the root folder, or {@code null} for the root folder itself.
     */
    private void assertMovedTargetIsMissing(long folderCnid, String folderName) throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .edit(image -> moveToParent(image, PRIVATE_DATA_CNID, "iNode27", folderCnid))
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            FSDirectory root = fs.getRootEntry().getDirectory();
            FSDirectory folder = folderName == null ? root : root.getEntry(folderName).getDirectory();
            assertThat("moved", folder.getEntry("iNode27"), is(notNullValue()));
            assertThat(fs.getPrivateDataDirectory(), is(notNullValue()));
            HfsPlusFile link = (HfsPlusFile) root.getEntry("arrest.txt").getFile();

            HfsPlusMissingHardLinkTargetTest.assertFailsNaming(link, "iNode27", "arrest.txt");
            assertThat(HfsPlusMissingHardLinkTargetTest.failureOf(link).getMessage(),
                containsString("is named iNode27 in the private data directory"));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testThreadRecordParentIsCheckedOnlyAgainstAKnownPrivateDirectory() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            HfsPlusDirectory privateData = fs.getPrivateDataDirectory();
            HfsPlusDirectory userFolder =
                (HfsPlusDirectory) fs.getRootEntry().getDirectory().getEntry(".fseventsd").getDirectory();

            assertThat(
                HardLinkTargets.findByCnid(fs, Kind.INODE, REFERENCE, privateData, KeyLookup.NOT_ANSWERED),
                is(notNullValue()));
            assertThat(
                HardLinkTargets.findByCnid(fs, Kind.INODE, REFERENCE, null, KeyLookup.NOT_ANSWERED),
                is(notNullValue()));
            // In the private data directory, after a lookup by key that did not fail: that lookup read the same key, so
            // it is not read again.
            assertThat(HardLinkTargets.findByCnid(fs, Kind.INODE, REFERENCE, privateData, KeyLookup.ANSWERED),
                is(nullValue()));
            // Taken although the given directory is not its parent: its parent's thread record names the parent the
            // private data directory, in the root folder.
            assertThat(
                HardLinkTargets.findByCnid(fs, Kind.INODE, REFERENCE, userFolder, KeyLookup.NOT_ANSWERED),
                is(notNullValue()));
        }
        finally
        {
            testFile.delete();
        }
    }

    /**
     * Moves a record to another parent: sets the parent ID before the name, wherever it is, which is in the record's
     * key and in its thread record.
     */
    private static void moveToParent(byte[] image, long parent, String name, long newParent)
    {
        byte[] key = ByteBuffer.allocate(4 + 2 + name.length() * 2)
            .putInt((int) parent).putShort((short) name.length()).put(name.getBytes(StandardCharsets.UTF_16BE))
            .array();
        int found = 0;
        for (int i = 0; i <= image.length - key.length; i++)
        {
            if (Arrays.equals(Arrays.copyOfRange(image, i, i + key.length), key))
            {
                BigEndian.setInt32(image, i, (int) newParent);
                found++;
            }
        }
        // The key and the thread record, and older copies of the catalog node in the journal, which is not read.
        assertThat("key and thread record found", found, is(greaterThanOrEqualTo(2)));
    }
}
