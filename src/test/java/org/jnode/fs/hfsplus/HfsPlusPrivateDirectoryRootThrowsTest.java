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
import java.nio.channels.ClosedByInterruptException;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;
import static org.junit.Assert.assertThrows;

/**
 * A root listing that throws (a truncated root-level record fails with an unchecked exception when its entry is
 * made) does not stop the lookup of a private directory by key. If the lookup by key finds nothing, the listing's
 * exception is thrown, as before, and nothing is remembered: the next call looks again. An interruption stops the
 * lookup at once.
 */
public class HfsPlusPrivateDirectoryRootThrowsTest
{
    private static final String RENAMED_PRIVATE_DATA = "\u0000\u0000\u0000\u0000HFS+ Private Dat4";

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testRootListingThatThrowsStillFindsThePrivateDirectoryByKey() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss)
                .throwingFor(1, new ArrayIndexOutOfBoundsException("truncated root record"));

            HfsPlusDirectory privateData = fs.getPrivateDataDirectory();

            assertThat(privateData, is(notNullValue()));
            assertThat(privateData.getDirectoryId(), is("18"));
            assertThat(errors.linesContaining("WARN", "could not be read (java.lang.ArrayIndexOutOfBoundsException",
                "found by key"), is(1L));
            assertThat(fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile().getLength(), is(1933L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testRootListingThatThrowsWithNothingFoundByKeyIsNotRemembered() throws Exception
    {
        // The private data directory is renamed, so that its lookup by key finds nothing; the root listing answers
        // its name with it once the listing works.
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).renameAll(PRIVATE_DATA, RENAMED_PRIVATE_DATA).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss)
                .substituting(PRIVATE_DATA, new CatalogNodeId(2), RENAMED_PRIVATE_DATA)
                .throwingFor(1, new ArrayIndexOutOfBoundsException("truncated root record"));

            assertThrows(ArrayIndexOutOfBoundsException.class, fs::getPrivateDataDirectory);
            HfsPlusDirectory privateData = fs.getPrivateDataDirectory();
            assertThat("looked for again once the listing works", privateData, is(notNullValue()));
            assertThat(privateData.getDirectoryId(), is("18"));
            assertThat(fs.rootLookups(PRIVATE_DATA), is(2));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testInterruptedRootListingIsNotFollowedByTheLookupByKey() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss)
                .throwingFor(1, new IllegalStateException(new ClosedByInterruptException()));

            IllegalStateException failure = assertThrows(IllegalStateException.class, fs::getPrivateDataDirectory);

            assertThat(Thread.interrupted(), is(true));
            assertThat(failure.getCause(), is(instanceOf(ClosedByInterruptException.class)));
        }
        finally
        {
            testFile.delete();
        }
    }
}
