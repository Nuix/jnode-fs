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
import static org.hamcrest.Matchers.arrayContaining;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.sameInstance;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;
import static org.junit.Assert.assertThrows;

/**
 * {@link HardLinkTargetLookup}: a lookup that fails with an IOException does not stop the next one, and the
 * exception for a missing target says why.
 *
 * <p>No image is known where the lookup by key fails with an IOException and the lookup by CNID does not (both end
 * at the same record), so those tests make the lookup by key fail in a subclass. The private directory's listing
 * misses iNode27 (see {@link ListingOverrideFileSystem}), so the later lookups run.</p>
 */
public class HardLinkTargetLookupTest
{
    private static final CatalogNodeId REFERENCE = new CatalogNodeId(27);

    private final IOException keyFailure = new IOException("key lookup failed");
    private final IOException cnidFailure = new IOException("CNID lookup failed");
    private File testFile;
    private FileDevice device;
    private HfsPlusFileSystem fs;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        device = new FileDevice(testFile, "r");
        fs = new ListingOverrideFileSystem(device, fss).override("iNode27", null);
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testFailedLookupByKeyFallsBackToTheLookupByCnid()
    {
        HfsPlusEntry inode = lookup(true, false).find(REFERENCE, "arrest.txt", 28);

        assertThat(inode.getName(), is("iNode27"));
        assertThat(inode.getParent() == null, is(true));
    }

    @Test
    public void testFailedLookupByKeyIsTheCauseWhenTheLookupByCnidFindsNothing()
    {
        MissingHardLinkTargetException failure = assertThrows(MissingHardLinkTargetException.class,
            () -> lookup(true, false).find(new CatalogNodeId(99), "arrest.txt", 28));

        assertThat(failure.getCause(), is(sameInstance(keyFailure)));
        assertThat(failure.getMessage(), containsString("Error looking up hard link target iNode99"));
        assertThat(failure.getTargetName(), is("iNode99"));
        assertThat(failure.getLinkCnid(), is(28L));
    }

    @Test
    public void testBothFailedLookupsAreKept()
    {
        MissingHardLinkTargetException failure = assertThrows(MissingHardLinkTargetException.class,
            () -> lookup(true, true).find(REFERENCE, "arrest.txt", 28));

        assertThat(failure.getCause(), is(sameInstance(keyFailure)));
        assertThat(failure.getSuppressed(), arrayContaining((Throwable) cnidFailure));
        assertThat(failure.getMessage(), containsString("key lookup failed; CNID lookup failed"));
    }

    @Test
    public void testDamagedThreadRecordIsReportedAsDamaged() throws Exception
    {
        File damaged = HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordField(PRIVATE_DATA, CatalogFolder.RECORD_TYPE_FOLDER, HfsPlusImageEditor.ID_OFFSET, 0x7fff0000L)
            .setThreadRecordShort(27, 8, 256)
            .save();
        try (FileDevice damagedDevice = new FileDevice(damaged, "r"))
        {
            HfsPlusFileSystem damagedFs = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName())
                .getFileSystemType(HfsPlusFileSystemType.ID).create(damagedDevice, true);
            HfsPlusFile link = (HfsPlusFile) damagedFs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile();

            MissingHardLinkTargetException failure = HfsPlusMissingHardLinkTargetTest.failureOf(link);
            assertThat(failure.getMessage(), containsString("The thread record for CNID 27 is damaged"));
            assertThat(failure.getCause().getCause() instanceof IllegalArgumentException, is(true));
        }
        finally
        {
            damaged.delete();
        }
    }

    /**
     * @return a lookup whose lookup by key, or by CNID, fails with an IOException.
     */
    private HardLinkTargetLookup lookup(boolean keyFails, boolean cnidFails)
    {
        return new HardLinkTargetLookup(fs, Kind.INODE)
        {
            @Override
            LeafRecord findInDirectory(HfsPlusDirectory directory, CatalogNodeId linkReference) throws IOException
            {
                if (keyFails)
                {
                    throw keyFailure;
                }
                return super.findInDirectory(directory, linkReference);
            }

            @Override
            LeafRecord findByCnid(CatalogNodeId linkReference, HardLinkTargets.KeyLookup keyLookup) throws IOException
            {
                if (cnidFails)
                {
                    throw cnidFailure;
                }
                return super.findByCnid(linkReference, keyLookup);
            }
        };
    }
}
