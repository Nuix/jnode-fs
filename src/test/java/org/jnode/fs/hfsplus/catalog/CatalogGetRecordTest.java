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

package org.jnode.fs.hfsplus.catalog;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Set;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.HfsPlusFileSystemType;
import org.jnode.fs.hfsplus.HfsPlusForkData;
import org.jnode.fs.hfsplus.HfsUnicodeString;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.Assert.assertThrows;

/**
 * {@link Catalog#getRecord(CatalogNodeId, HfsUnicodeString)} on catalogs whose root is an index node, so that the
 * lookup must descend through the index to the right leaf node.
 */
public class CatalogGetRecordTest
{
    /** The largest CNID in the test images is below this. */
    private static final int CNID_LIMIT = 100;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test(timeout = 30000)
    public void testFindsEveryRecordOfTheHardLinkedDirectoriesImage() throws Exception
    {
        assertFindsEveryRecord("org/jnode/fs/hfsplus/hard-linked-directories.dmg");
    }

    @Test(timeout = 30000)
    public void testFindsEveryRecordOfTheAttributesImage() throws Exception
    {
        assertFindsEveryRecord("org/jnode/fs/hfsplus/attributes.dd");
    }

    @Test(timeout = 30000)
    public void testReturnsNullForAKeyThatIsNotThere() throws Exception
    {
        File testFile = FileSystemTestUtils.getTestFile("org/jnode/fs/hfsplus/hard-linked-directories.dmg");
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            Catalog catalog = mount(device).getCatalog();

            assertThat(catalog.getRecord(new CatalogNodeId(2), new HfsUnicodeString("no such file")), is(nullValue()));
            assertThat(catalog.getRecord(new CatalogNodeId(0x7fff0000), new HfsUnicodeString("")), is(nullValue()));
            assertThat(catalog.getRecord(new CatalogNodeId(0), new HfsUnicodeString("")), is(nullValue()));

            // A name that exists, under another parent.
            assertThat(catalog.getRecord(new CatalogNodeId(2), new HfsUnicodeString("dir_25")), is(nullValue()));
            assertThat(catalog.getRecord(new CatalogNodeId(19), new HfsUnicodeString("dir_25")), is(notNullValue()));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test(timeout = 30000)
    public void testUncheckedFailureReadingTheCatalogForkIsAnIOException() throws Exception
    {
        File testFile = FileSystemTestUtils.getTestFile("org/jnode/fs/hfsplus/hard-linked-directories.dmg");
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            Catalog catalog = mount(device).getCatalog();
            // No image is known whose catalog fork fails to read with an unchecked exception (such as the sanity
            // check in HfsPlusForkData.read), so the fork is replaced by one that does.
            Field catalogFile = Catalog.class.getDeclaredField("catalogFile");
            catalogFile.setAccessible(true);
            catalogFile.set(catalog, new HfsPlusForkData(new CatalogNodeId(4), 0, 0, 0)
            {
                @Override
                public void read(HfsPlusFileSystem fileSystem, long offset, ByteBuffer buffer)
                {
                    throw new IllegalStateException("damaged fork");
                }
            });

            IOException failure = assertThrows(IOException.class,
                () -> catalog.getRecord(new CatalogNodeId(19), new HfsUnicodeString("dir_25")));
            assertThat(failure.getMessage(), containsString("looking up"));
            assertThat(failure.getCause(), is(instanceOf(IllegalStateException.class)));
        }
        finally
        {
            testFile.delete();
        }
    }

    /**
     * Lists every leaf record of the catalog through {@link Catalog#getRecords(CatalogNodeId)}, and checks that the
     * lookup by its exact key returns that record.
     */
    private void assertFindsEveryRecord(String path) throws Exception
    {
        File testFile = FileSystemTestUtils.getTestFile(path);
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            Catalog catalog = mount(device).getCatalog();
            assertThat("root is an index node", catalog.getBTHeaderRecord().getTreeDepth() > 1, is(true));

            Set<String> keys = new HashSet<>();
            for (int parent = 0; parent < CNID_LIMIT; parent++)
            {
                for (LeafRecord record : catalog.getRecords(new CatalogNodeId(parent)))
                {
                    CatalogKey key = (CatalogKey) record.getKey();
                    LeafRecord found = catalog.getRecord(key.getParentId(), key.getNodeName());

                    assertThat(key.toString(), found, is(notNullValue()));
                    assertThat(key.toString(), found.getKey().toString(), is(key.toString()));
                    assertThat(key.toString(), found.getData(), is(record.getData()));
                    keys.add(key.toString());
                }
            }
            assertThat(keys.size(), is((int) catalog.getBTHeaderRecord().getLeafRecords()));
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
