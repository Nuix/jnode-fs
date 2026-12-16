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
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.hfsplus.catalog.CatalogKey;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;
import static org.junit.Assert.assertThrows;

/**
 * {@link Catalog#getRecord(CatalogNodeId, HfsUnicodeString)} on a real volume whose root folder's 304 records span
 * many leaf nodes of a two-level catalog B-tree (see {@code SOURCE.md}).
 *
 * <p>For {@code "\0\0\0\0HFS+ Private Data"} the first descent (Java order: NUL first) reaches leaf node 23, which
 * starts with the root folder's thread records, and the second descent (the prefix before the NUL, then
 * {@code U+FFFF}) reaches leaf node 17, which holds the root folder's last names in HFS+ order and the private data
 * directory. Damaging either node shows each branch of the second descent.</p>
 *
 * <p>The descent orders names as Java strings, not with the case folding of HFS+, so a name that case folding orders
 * differently against an index key is looked for in the wrong leaf node and missed (a known limit, pinned here).</p>
 */
public class CatalogMultiLeafRootTest
{
    private static final String IMAGE = "org/jnode/fs/hfsplus/multi-leaf-root.dmg";
    private static final long FIRST_DESCENT_LEAF = 23;
    private static final long SECOND_DESCENT_LEAF = 17;
    private static final int MAP_NODE = 2;

    private File testFile;
    private FileDevice device;

    @After
    public void tearDown() throws Exception
    {
        if (device != null)
        {
            device.close();
        }
        testFile.delete();
    }

    @Test
    public void testFirstDescentFailsAndTheSecondFindsTheName() throws Exception
    {
        Catalog catalog = mount(HfsPlusImageEditor.open(IMAGE)
            .edit(CatalogNodeEdits.setNodeKind(FIRST_DESCENT_LEAF, MAP_NODE)));

        LeafRecord record = catalog.getRecord(CatalogNodeId.HFSPLUS_ROOT_CNID, new HfsUnicodeString(PRIVATE_DATA));

        assertThat(record, is(notNullValue()));
        assertThat(new CatalogFolder(record.getData()).getFolderId().getId(), is(16L));
    }

    @Test
    public void testFirstDescentFailsAndTheSecondFindsNothingThrowsTheFirstFailure() throws Exception
    {
        Catalog catalog = mount(HfsPlusImageEditor.open(IMAGE)
            .edit(CatalogNodeEdits.setNodeKind(FIRST_DESCENT_LEAF, MAP_NODE)));

        IOException failure = assertThrows(IOException.class, () -> catalog.getRecord(CatalogNodeId.HFSPLUS_ROOT_CNID,
            new HfsUnicodeString("\u0000\u0000\u0000\u0000HFS+ Private Dat4")));

        assertThat(failure.getMessage(), containsString("Damaged catalog node " + FIRST_DESCENT_LEAF));
        assertThat("the second descent did not fail", failure.getSuppressed().length, is(0));
    }

    @Test
    public void testBothDescentsFailThrowsTheFirstFailureWithTheSecondSuppressed() throws Exception
    {
        Catalog catalog = mount(HfsPlusImageEditor.open(IMAGE)
            .edit(CatalogNodeEdits.setNodeKind(FIRST_DESCENT_LEAF, MAP_NODE))
            .edit(CatalogNodeEdits.setNodeKind(SECOND_DESCENT_LEAF, MAP_NODE)));

        IOException failure = assertThrows(IOException.class,
            () -> catalog.getRecord(CatalogNodeId.HFSPLUS_ROOT_CNID, new HfsUnicodeString(PRIVATE_DATA)));

        assertThat(failure.getMessage(), containsString("Damaged catalog node " + FIRST_DESCENT_LEAF));
        assertThat(failure.getSuppressed().length, is(1));
        assertThat(failure.getSuppressed()[0].getMessage(),
            containsString("Damaged catalog node " + SECOND_DESCENT_LEAF));
    }

    /**
     * Pins a known limit. The index keys are in HFS+ order, case folded: {@code afile110.txt} ... {@code afile96.txt},
     * then {@code Zfile101.txt} ... {@code Zfile92.txt}. The descent compares in Java order (Z before a) and stops at
     * the first index key greater than the name: {@code Zfile92.txt} stops at {@code afile110.txt} and is looked for
     * in the first leaf node; {@code link.txt}, which HFS+ puts before every {@code Zfile} key, passes them all and is
     * looked for in the leaf node of {@code Zfile92.txt}. Both are missed; the listing still lists them.
     */
    @Test
    public void testNamesThatCaseFoldingOrdersDifferentlyFromTheIndexKeysAreMissed() throws Exception
    {
        Catalog catalog = mount(HfsPlusImageEditor.open(IMAGE));
        CatalogNodeId root = CatalogNodeId.HFSPLUS_ROOT_CNID;

        for (String missed : new String[] {"link.txt", "Zfile92.txt"})
        {
            assertThat(missed, catalog.getRecord(root, new HfsUnicodeString(missed)), is(nullValue()));
            assertThat(missed + " is listed", catalog.getRecords(root).stream()
                .anyMatch(record -> missed.equals(nameOf(record))), is(true));
        }
        assertThat("a name ordered alike is found",
            catalog.getRecord(root, new HfsUnicodeString("afile50.txt")), is(notNullValue()));
    }

    private Catalog mount(HfsPlusImageEditor editor) throws Exception
    {
        testFile = editor.save();
        device = new FileDevice(testFile, "r");
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        return fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true).getCatalog();
    }

    private static String nameOf(LeafRecord record)
    {
        HfsUnicodeString name = ((CatalogKey) record.getKey()).getNodeName();
        return name == null ? null : name.getUnicodeString();
    }
}
