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
import org.jnode.fs.hfsplus.catalog.Catalog;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;
import static org.junit.Assert.assertThrows;

/**
 * {@link Catalog#getRecord(CatalogNodeId, HfsUnicodeString)} fails with an {@link IOException}, rather than finding
 * nothing, where the descent reaches a node that is neither an index nor a leaf node, or an index node without
 * records; and it still descends where an index key is damaged so that it is greater than the key sought.
 *
 * <p>In the image the root is index node 3, whose records point at leaf node 2 (first key (1, volume name)) and leaf
 * node 1; (23, clone) is in leaf node 1 and (19, dir_25) in leaf node 2.</p>
 */
public class HfsPlusCatalogNodeKindTest
{
    private static final int MAP_NODE = 2;
    private static final String PRIVATE_DIRECTORY_DATA = ".HFS+ Private Directory Data\r";

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test(timeout = 30000)
    public void testNodeThatIsNeitherIndexNorLeafIsDamaged() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).edit(CatalogNodeEdits.setNodeKind(1, MAP_NODE))
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            Catalog catalog = mount(device).getCatalog();

            IOException failure = assertThrows(IOException.class,
                () -> catalog.getRecord(new CatalogNodeId(23), new HfsUnicodeString("clone")));
            assertThat(failure.getMessage(), containsString("Damaged catalog node 1"));
            assertThat(catalog.getRecord(new CatalogNodeId(19), new HfsUnicodeString("dir_25")), is(notNullValue()));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test(timeout = 30000)
    public void testIndexNodeWithoutRecordsIsDamaged() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).edit(CatalogNodeEdits.clearRecordCount(3)).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            Catalog catalog = mount(device).getCatalog();

            IOException failure = assertThrows(IOException.class,
                () -> catalog.getRecord(new CatalogNodeId(19), new HfsUnicodeString("dir_25")));
            assertThat(failure.getMessage(), containsString("Damaged catalog node 3"));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test(timeout = 30000)
    public void testDamagedNodeIsTheCauseOfAMissingTargetAndTheLookupByCnidStillRuns() throws Exception
    {
        // Leaf node 2 holds dir_25 and its private directory: the listing reads as empty, the lookup by key fails,
        // and the lookup by CNID finds the thread record in leaf node 1, then fails on leaf node 2.
        LeafRecord privateDirectoryRecord = privateDirectoryRecord();
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).edit(CatalogNodeEdits.setNodeKind(2, MAP_NODE))
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            // The root's records are in leaf node 2 too, so the private directory is made from the undamaged record.
            HfsPlusFileSystem fs = new HfsPlusFileSystem(device, true, fss.getFileSystemType(HfsPlusFileSystemType.ID))
            {
                @Override
                HfsPlusDirectory findPrivateDirectory(HardLinkTargets.Kind kind)
                {
                    return new HfsPlusDirectory(new HfsPlusEntry(this, null, PRIVATE_DIRECTORY_DATA,
                        privateDirectoryRecord));
                }
            };
            fs.read();
            HardLinkTargetLookup lookup = new HardLinkTargetLookup(fs, HardLinkTargets.Kind.DIRECTORY);

            MissingHardLinkTargetException failure = assertThrows(MissingHardLinkTargetException.class,
                () -> lookup.find(new CatalogNodeId(25), "clone", 26));

            assertThat(failure.getCause().getMessage(), containsString("Damaged catalog node 2"));
            assertThat(failure.getSuppressed().length, is(1));
            assertThat(failure.getSuppressed()[0].getMessage(), containsString("Damaged catalog node 2"));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test(timeout = 30000)
    public void testKeyBeforeADamagedFirstIndexKeyIsLookedForInTheFirstChild() throws Exception
    {
        String volumeName = volumeName();
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .edit(CatalogNodeEdits.setFirstIndexKeyParent(3, 0x7fff0000L))
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            Catalog catalog = mount(device).getCatalog();

            assertThat(catalog.getRecord(new CatalogNodeId(1), new HfsUnicodeString(volumeName)), is(notNullValue()));
        }
        finally
        {
            testFile.delete();
        }
    }

    private LeafRecord privateDirectoryRecord() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            return mount(device).getCatalog().getRecord(new CatalogNodeId(2),
                new HfsUnicodeString(PRIVATE_DIRECTORY_DATA));
        }
        finally
        {
            testFile.delete();
        }
    }

    private String volumeName() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            return mount(device).getVolumeName();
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
