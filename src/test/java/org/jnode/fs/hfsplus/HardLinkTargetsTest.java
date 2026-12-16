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
import java.io.IOException;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.HardLinkTargets.Kind;
import org.jnode.fs.hfsplus.HardLinkTargets.KeyLookup;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.junit.Assert.assertThrows;

/**
 * The two fallback lookups of {@link HardLinkTargets} on their own: by key in the private directory, which needs no
 * thread record and takes any CNID, and by CNID; and their failure on a damaged catalog.
 *
 * <p>No image is known whose private directory listing misses a target that the lookup by key finds, so the lookup by
 * key is tested here rather than through {@link HfsPlusFile#getHardLinkFile()}.</p>
 */
public class HardLinkTargetsTest
{
    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testFindsINodeByKeyWithoutItsThreadRecord() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).moveThreadRecord(27, 0x7fff0001L).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            CatalogNodeId reference = new CatalogNodeId(27);

            LeafRecord record =
                HardLinkTargets.findInDirectory(fs, Kind.INODE, reference, fs.getPrivateDataDirectory());
            assertThat(new CatalogFile(record.getData()).getFileId().getId(), is(27L));
            assertThat(
                HardLinkTargets.findByCnid(fs, Kind.INODE, reference, null, KeyLookup.NOT_ANSWERED),
                is(nullValue()));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testFindsINodeByKeyWhenItsNumberIsNotItsCnid() throws Exception
    {
        // As on a volume older than macOS 10.5: the link reference number is not the inode's CNID.
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).renameAll("iNode27", "iNode99").save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            CatalogNodeId reference = new CatalogNodeId(99);

            LeafRecord record =
                HardLinkTargets.findInDirectory(fs, Kind.INODE, reference, fs.getPrivateDataDirectory());
            assertThat(new CatalogFile(record.getData()).getFileId().getId(), is(27L));
            assertThat(
                HardLinkTargets.findByCnid(fs, Kind.INODE, reference, null, KeyLookup.NOT_ANSWERED),
                is(nullValue()));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testFindsDirectoryByKeyWithoutItsThreadRecord() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).moveThreadRecord(25, 0x7fff0001L).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            CatalogNodeId reference = new CatalogNodeId(25);

            LeafRecord record = HardLinkTargets.findInDirectory(fs, Kind.DIRECTORY, reference,
                fs.getPrivateDirectoryDataDirectory());
            assertThat(new CatalogFolder(record.getData()).getFolderId().getId(), is(25L));
            assertThat(
                HardLinkTargets.findByCnid(fs, Kind.DIRECTORY, reference, null, KeyLookup.NOT_ANSWERED),
                is(nullValue()));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testLookupByKeyRejectsARecordOfTheWrongKind() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordType("iNode27", CatalogFile.RECORD_TYPE_FILE, CatalogFolder.RECORD_TYPE_FOLDER)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat(HardLinkTargets.findInDirectory(fs, Kind.INODE,
                new CatalogNodeId(27), fs.getPrivateDataDirectory()), is(nullValue()));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test(timeout = 30000)
    public void testDamagedCatalogNodeFailsWithIOException() throws Exception
    {
        // Node 1 of the image holds the thread record of dir_25 (CNID 25); node 2 holds dir_25's own record. Node 1 is
        // made a map node, which a descent cannot read.
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .edit(CatalogNodeEdits.setNodeKind(1, 2))
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            CatalogNodeId reference = new CatalogNodeId(25);

            IOException failure = assertThrows(IOException.class,
                () -> HardLinkTargets.findByCnid(fs, Kind.DIRECTORY, reference, null, KeyLookup.NOT_ANSWERED));
            assertThat(failure.getMessage(), containsString("Damaged catalog node 1"));
            assertThat(HardLinkTargets.findInDirectory(fs, Kind.DIRECTORY, reference,
                fs.getPrivateDirectoryDataDirectory()) == null, is(false));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test(timeout = 30000)
    public void testIndexThatPointsBackUpFailsWithIOException() throws Exception
    {
        // Node 3 is the root index node of the image.
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .edit(CatalogNodeEdits.pointIndexRecordsAt(3, 3))
            .save();
        try (CountingFileDevice device = new CountingFileDevice(testFile))
        {
            HfsPlusFileSystem fs = mount(device);
            long before = device.reads;
            IOException failure = assertThrows(IOException.class,
                () -> HardLinkTargets.findByCnid(fs, Kind.DIRECTORY, new CatalogNodeId(25),
                    null, KeyLookup.NOT_ANSWERED));
            assertThat(failure.getMessage(), containsString("deeper than 32 levels"));
            // One node read per level: the descent stops at the cap, not at the timeout.
            assertThat(device.reads - before, is(both(greaterThanOrEqualTo(32L)).and(lessThanOrEqualTo(64L))));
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
