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
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * A private data directory whose own catalog record is damaged, on a real image: the root listing fails, the lookup by
 * key fails (logged once for the volume), and a typed link is still found by CNID. The failure to find the private
 * data directory is not logged again at warning level by each link that is found by CNID, and no warning carries a
 * raw control character (the private data directory's name starts with four NUL characters).
 *
 * <p>The image's catalog is one leaf node. The key of the private data directory's folder record is damaged (its
 * name length runs past the node): parsing the whole node fails, while a lookup of another key skips the damaged
 * record, so the link and its inode's thread and file records are still read. Parsing the whole node is how the root
 * folder's own record and the root listing are read, so the root folder's record is taken from the intact image and
 * the root directory lists nothing (see {@link RootOverrideFileSystem}).</p>
 */
public class HfsPlusPrivateDirectoryKeyDamagedTest
{
    private static final int INSTANCES = 20;
    private static final String KEY_FAILED = "looking it up by key failed";

    private File testFile;
    private FileDevice device;
    private HfsPlusFileSystem fs;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        LeafRecord rootFolder;
        File intact = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice intactDevice = new FileDevice(intact, "r"))
        {
            rootFolder = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(intactDevice, true).getCatalog()
                .getRecord(CatalogNodeId.HFSPLUS_POR_CNID);
        }
        finally
        {
            intact.delete();
        }

        testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .breakKeyName(PRIVATE_DATA, CatalogFolder.RECORD_TYPE_FOLDER)
            .save();
        device = new FileDevice(testFile, "r");
        fs = new RootOverrideFileSystem(device, fss)
            .withRootRecord(rootFolder)
            .withoutTheRealListing()
            .hiding(PRIVATE_DATA);
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testPrivateDirectoryFailureIsWarnedOnceWhileLinksAreFoundByCnid() throws Exception
    {
        try (StandardErrorCapture errors = new StandardErrorCapture())
        {
            for (int i = 0; i < INSTANCES; i++)
            {
                HfsPlusFile link = link("arrest.txt");
                assertThat(link.isHardLinked(), is(true));
                ByteBuffer content = ByteBuffer.allocate((int) link.getLength());
                link.read(0, content);
                assertThat(content.capacity(), is(1933));
            }

            assertThat(fs.getPrivateDataDirectory(), is(nullValue()));
            assertThat("one warning for the volume", errors.linesContaining("WARN", KEY_FAILED), is(1L));
            assertThat("not warned again by each link found by CNID",
                errors.linesContaining("WARN", "Error finding the private data directory"), is(0L));
        }
    }

    @Test
    public void testWarningsCarryNoControlCharacters() throws Exception
    {
        try (StandardErrorCapture errors = new StandardErrorCapture())
        {
            assertThat(fs.getPrivateDataDirectory(), is(nullValue()));

            assertThat(errors.linesContaining("WARN", KEY_FAILED), is(1L));
            assertThat("the name's NUL characters are escaped",
                errors.linesContaining("WARN", KEY_FAILED, "\\u0000\\u0000\\u0000\\u0000HFS+ Private Data"), is(1L));
            assertThat(errors.linesMatching(line -> line.contains("WARN") && hasControlCharacter(line)), is(0L));
        }
    }

    private static boolean hasControlCharacter(String line)
    {
        return line.chars().anyMatch(c -> c < 0x20 && c != '\t');
    }

    private HfsPlusFile link(String name) throws Exception
    {
        return new HfsPlusFile(new HfsPlusEntry(fs, null, name,
            fs.getCatalog().getRecord(CatalogNodeId.HFSPLUS_ROOT_CNID, new HfsUnicodeString(name))));
    }
}
