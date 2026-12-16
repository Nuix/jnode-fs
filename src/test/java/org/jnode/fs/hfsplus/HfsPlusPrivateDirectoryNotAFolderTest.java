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
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FSDirectory;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * A root entry named like a private directory that is a file record is not taken as that directory; links then find
 * their targets by CNID. A directory hard link placeholder there would otherwise need its own lookup to list itself,
 * and recurse until the stack overflows. And a root listing that failed to load is not remembered as "the private
 * directory is not there".
 *
 * <p>No file record in the test images has a name as long as a private directory's, and a name cannot be lengthened in
 * place, so the root's listing, loaded from the image, answers the private directory's name with a real link record of
 * the image (see {@link RootOverrideFileSystem}).</p>
 */
public class HfsPlusPrivateDirectoryNotAFolderTest
{
    private static final String PRIVATE_DIRECTORY_DATA = ".HFS+ Private Directory Data\r";
    private static final String RENAMED_PRIVATE_DATA = "\u0000\u0000\u0000\u0000HFS+ Private Dat4";

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test(timeout = 30000)
    public void testDirectoryLinkPlaceholderNamedLikeThePrivateDirectoryDataDirectoryIsNotIt() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss)
                .substituting(PRIVATE_DIRECTORY_DATA, new CatalogNodeId(23), "clone");

            assertThat(fs.getPrivateDirectoryDataDirectory(), is(nullValue()));
            FSDirectory clone = fs.getRootEntry().getDirectory().getEntry("dir1").getDirectory().getEntry("clone")
                .getDirectory();
            assertThat(clone.getEntry("file.txt").getFile().getLength(), is(38L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test(timeout = 30000)
    public void testFileNamedLikeThePrivateDataDirectoryIsNotIt() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss)
                .substituting(PRIVATE_DATA, new CatalogNodeId(2), "diapers.txt");

            assertThat(fs.getPrivateDataDirectory(), is(nullValue()));
            assertThat(fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile().getLength(), is(1933L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testRootListingThatFailedIsNotRememberedAsNoPrivateDirectory() throws Exception
    {
        // The private data directory is renamed, so that its lookup by key finds nothing; the root listing answers
        // its name with it once the listing loads.
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).renameAll(PRIVATE_DATA, RENAMED_PRIVATE_DATA).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss)
                .substituting(PRIVATE_DATA, new CatalogNodeId(2), RENAMED_PRIVATE_DATA)
                .unlistedFor(1);

            assertThat("the listing failed, and the lookup by key found nothing", fs.getPrivateDataDirectory(),
                is(nullValue()));
            HfsPlusDirectory privateData = fs.getPrivateDataDirectory();
            assertThat("looked for again once the listing loads", privateData, is(notNullValue()));
            assertThat(privateData.getDirectoryId(), is("18"));
            assertThat(fs.rootLookups(PRIVATE_DATA), is(2));
        }
        finally
        {
            testFile.delete();
        }
    }
}
