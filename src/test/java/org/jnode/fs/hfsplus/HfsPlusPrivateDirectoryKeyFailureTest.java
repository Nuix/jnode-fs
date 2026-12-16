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
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * A private directory that the root listing does not list, and whose lookup by key fails on a damaged catalog node:
 * the failure is logged once per volume, at warning level, and not remembered, so each call looks again.
 *
 * <p>The image's catalog is one leaf node, which is also its root node; its kind is set to a map node, so that every
 * descent of the catalog B-tree fails. The root folder's record is read from the undamaged image, and the root
 * directory hides the private data directory's name without reading the catalog (see
 * {@link RootOverrideFileSystem}).</p>
 */
public class HfsPlusPrivateDirectoryKeyFailureTest
{
    private static final int CALLS = 50;
    private static final int MAP_NODE = 2;

    @Test
    public void testFailedLookupByKeyIsLoggedOncePerVolumeAndMadeAgainOnEachCall() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        LeafRecord rootFolder;
        long rootNode;
        File intact = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(intact, "r"))
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            rootFolder = fs.getCatalog().getRecord(CatalogNodeId.HFSPLUS_POR_CNID);
            rootNode = fs.getCatalog().getBTHeaderRecord().getRootNode();
        }
        finally
        {
            intact.delete();
        }

        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).edit(CatalogNodeEdits.setNodeKind(rootNode, MAP_NODE))
            .save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss)
                .withRootRecord(rootFolder)
                .withoutTheRealListing()
                .hiding(PRIVATE_DATA);

            for (int i = 0; i < CALLS; i++)
            {
                assertThat(fs.getPrivateDataDirectory(), is(nullValue()));
            }

            assertThat("looked for again on each call", fs.rootLookups(PRIVATE_DATA), is(CALLS));
            assertThat("one warning for the volume",
                errors.linesContaining("WARN", "private data directory", "looking it up by key failed"), is(1L));
        }
        finally
        {
            testFile.delete();
        }
    }
}
