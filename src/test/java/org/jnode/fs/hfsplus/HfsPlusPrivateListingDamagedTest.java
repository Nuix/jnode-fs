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
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;
import static org.junit.Assert.assertThrows;

/**
 * A private directory whose listing genuinely fails to load, on a real image: the listing is logged once and not read
 * again, the lookup by key fails in the same damaged leaf node, and the lookup by CNID still finds the target.
 *
 * <p>The image's catalog has two leaf nodes: node 2 holds the root folder's records and the private directory data
 * directory (CNID 19) with {@code dir_25}; node 1 holds CNIDs 20 and up, with the links {@code dir1/clone} and
 * {@code dir2/clone} and the thread record of {@code dir_25}. The private directory data directory's folder record is
 * given the damaged CNID 46, so that its listing and the key {@code (46, dir_25)} land in node 1, whose first record's
 * offset is broken: parsing the whole node (a listing) fails, while a lookup by key skips the damaged record. The
 * thread record of {@code dir_25} still names CNID 19, whose own thread record puts it in the root folder under the
 * private directory's name.</p>
 */
public class HfsPlusPrivateListingDamagedTest
{
    private static final String PRIVATE_DIRECTORY_DATA = ".HFS+ Private Directory Data\r";
    private static final int INSTANCES = 200;

    private File testFile;
    private FileDevice device;
    private HfsPlusFileSystem fs;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .setRecordField(PRIVATE_DIRECTORY_DATA, CatalogFolder.RECORD_TYPE_FOLDER, HfsPlusImageEditor.ID_OFFSET, 46)
            .edit(CatalogNodeEdits.breakFirstRecordOffset(1))
            .save();
        device = new FileDevice(testFile, "r");
        fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testFailedListingIsLoggedOnceAndTheTargetIsFoundByCnid() throws Exception
    {
        try (StandardErrorCapture errors = new StandardErrorCapture())
        {
            for (int i = 0; i < INSTANCES; i++)
            {
                assertThat(new HfsPlusDirectory(link("clone")).getHardLinkFolder().getFolderId().getId(), is(25L));
            }

            HfsPlusDirectory privateDirectoryData = fs.getPrivateDirectoryDataDirectory();
            assertThat(privateDirectoryData, is(notNullValue()));
            assertThat("the listing failed to load", privateDirectoryData.isListed(), is(false));
            assertThat(fs.hardLinkLookups().isPrivateListingFailed(Kind.DIRECTORY), is(true));
            assertThat("loaded once", errors.linesContaining("unable to read directory entries"), is(1L));
            assertThat("one warning for the volume", errors.linesContaining("could not be loaded"), is(1L));
            // The lookup by key fails in the damaged node on every instance, and the target is then found by CNID:
            // warned once for the volume, at debug level after that.
            assertThat(errors.linesContaining("WARN", "dir_25", "could not be read"), is(1L));
        }
    }

    @Test
    public void testLookupByKeyFailsWhileTheLookupByCnidWorks() throws Exception
    {
        HardLinkTargetLookup lookup = new HardLinkTargetLookup(fs, Kind.DIRECTORY);
        CatalogNodeId reference = new CatalogNodeId(25);

        assertThrows(IOException.class,
            () -> lookup.findInDirectory(lookup.privateDirectory(), reference));
        LeafRecord record = lookup.findByCnid(reference, HardLinkTargets.KeyLookup.NOT_ANSWERED);
        assertThat(Kind.DIRECTORY.cnidOf(record), is(25L));
    }

    /**
     * @return the entry of a directory link, read by key: its parent's listing is in the damaged node.
     */
    private HfsPlusEntry link(String name) throws Exception
    {
        LeafRecord record = fs.getCatalog().getRecord(new CatalogNodeId(23), new HfsUnicodeString(name));
        return new HfsPlusEntry(fs, null, name, record);
    }
}
