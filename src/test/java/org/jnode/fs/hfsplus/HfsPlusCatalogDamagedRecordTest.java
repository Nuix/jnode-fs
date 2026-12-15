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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.Catalog;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.catalog.CatalogThread;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;
import static org.junit.Assert.assertThrows;

/**
 * {@link Catalog#getRecord(CatalogNodeId, HfsUnicodeString)} in a leaf node with one damaged record: the other
 * records of the node are still found; a key that no readable record has fails, since it may be the damaged one.
 *
 * <p>Node 1 of the image is a leaf node that holds the thread records of the hard-linked directories (CNID 25 among
 * them); its first record's offset is pointed past the end of the node.</p>
 */
public class HfsPlusCatalogDamagedRecordTest
{
    private File testFile;
    private FileDevice device;
    private Catalog catalog;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).edit(CatalogNodeEdits.breakFirstRecordOffset(1)).save();
        device = new FileDevice(testFile, "r");
        catalog = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true).getCatalog();
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testRecordAfterADamagedOneIsFound() throws Exception
    {
        LeafRecord thread = catalog.getRecord(new CatalogNodeId(25), new HfsUnicodeString(""));

        assertThat(thread, is(notNullValue()));
        assertThat(new CatalogThread(thread.getData()).getNodeName().getUnicodeString(), is("dir_25"));
    }

    @Test
    public void testKeyNotFoundInANodeWithADamagedRecordFails()
    {
        IOException failure = assertThrows(IOException.class,
            () -> catalog.getRecord(new CatalogNodeId(25), new HfsUnicodeString("no such name")));

        assertThat(failure.getMessage(), containsString("Damaged catalog node 1: 1 record(s) could not be read"));
    }

    @Test
    public void testDamagedRecordCountIsBoundedByTheOffsetsThatFitInTheNode() throws Exception
    {
        File damaged = HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .edit(CatalogNodeEdits.setRecordCount(1, 0xffff))
            .save();
        try (FileDevice damagedDevice = new FileDevice(damaged, "r"))
        {
            FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
            Catalog damagedCatalog = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(damagedDevice, true)
                .getCatalog();
            int offsetsThatFit = (damagedCatalog.getBTHeaderRecord().getNodeSize() - 14) / 2 - 1;

            IOException failure = assertThrows(IOException.class,
                () -> damagedCatalog.getRecord(new CatalogNodeId(25), new HfsUnicodeString("no such name")));

            Matcher skipped = Pattern.compile("(\\d+) record\\(s\\) could not be read").matcher(failure.getMessage());
            assertThat(failure.getMessage(), skipped.find(), is(true));
            assertThat(Integer.parseInt(skipped.group(1)), is(lessThanOrEqualTo(offsetsThatFit)));
        }
        finally
        {
            damaged.delete();
        }
    }
}
