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
import org.jnode.driver.block.FileDevice;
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
 * A private directory that the root directory's listing does not list, or that the listing failed to find, is looked
 * up by its key in the root folder; only a folder record is taken.
 *
 * <p>No image is known whose root listing misses an entry that the catalog holds under the root folder's key, so the
 * root directory hides the private data directory's name from its listing (see {@link RootOverrideFileSystem}); the
 * catalog is the real image's. {@link #MULTI_LEAF_IMAGE} is a real volume whose root folder's records span two leaf
 * nodes (see {@code SOURCE.md}).</p>
 */
public class HfsPlusPrivateDirectoryByKeyTest
{
    static final String MULTI_LEAF_IMAGE = "org/jnode/fs/hfsplus/multi-leaf-root.dmg";

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testPrivateDataDirectoryMissingFromTheRootListingIsFoundByKey() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss).hiding(PRIVATE_DATA);
            assertThat("hidden from the listing", fs.getRootEntry().getDirectory().getEntry(PRIVATE_DATA),
                is(nullValue()));

            HfsPlusDirectory privateData = fs.getPrivateDataDirectory();

            assertThat(privateData, is(notNullValue()));
            assertThat(privateData.getDirectoryId(), is("18"));
            assertThat(fs.getPrivateDataDirectory(), is(privateData));
            HfsPlusFile link = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile();
            HfsPlusEntry inode = link.getHardLinkFile().getEntry();
            assertThat(inode.getName(), is("iNode27"));
            assertThat("found in its listing", inode.getParent() == privateData, is(true));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testPrivateDataDirectoryIsFoundByKeyWhenTheRootFolderSpansSeveralLeafNodes() throws Exception
    {
        // HFS+ sorts "\0\0\0\0HFS+ Private Data" after the root folder's other names, in the second leaf node.
        File testFile = HfsPlusImageEditor.open(MULTI_LEAF_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss).hiding(PRIVATE_DATA);

            HfsPlusDirectory privateData = fs.getPrivateDataDirectory();

            assertThat(privateData, is(notNullValue()));
            assertThat(privateData.getDirectoryId(), is("16"));
            HfsPlusFile link = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("link.txt").getFile();
            assertThat(link.getHardLinkFile().getEntry().getName(), is("iNode318"));
            ByteBuffer content = ByteBuffer.allocate((int) link.getLength());
            link.read(0, content);
            assertThat(new String(content.array(), StandardCharsets.US_ASCII), is("hello-inode\n"));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testPrivateDataDirectoryIsFoundByKeyWhenTheRootListingFails() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss).unlistedFor(1);

            HfsPlusDirectory privateData = fs.getPrivateDataDirectory();

            assertThat(privateData, is(notNullValue()));
            assertThat(privateData.getDirectoryId(), is("18"));
            assertThat(errors.linesContaining("WARN", "could not be listed", "found by key"), is(1L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testRecordFoundByKeyThatIsNotAFolderIsNotTaken() throws Exception
    {
        // A folder record's data is shorter than a file record's: it cannot be read as an entry's. The listing would
        // fail on it too, so the root directory's listing is not loaded.
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordType(PRIVATE_DATA, CatalogFolder.RECORD_TYPE_FOLDER, CatalogFile.RECORD_TYPE_FILE)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss).withoutTheRealListing();

            assertThat(fs.getPrivateDataDirectory(), is(nullValue()));
            assertThat(errors.linesContaining("found by key"), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }
}
