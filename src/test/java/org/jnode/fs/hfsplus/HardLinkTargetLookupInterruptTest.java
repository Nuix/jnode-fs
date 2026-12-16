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
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.channels.ClosedByInterruptException;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.HardLinkTargets.Kind;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.junit.Assert.assertThrows;

/**
 * {@link HardLinkTargetLookup}: an interruption (not a {@link SocketTimeoutException}, a timed-out read) stops the
 * lookups at once, with an {@link IllegalStateException} that
 * is not a {@link MissingHardLinkTargetException} and the thread's interrupt flag set; and an unchecked exception from
 * any lookup is a recorded failure, after which the next lookup runs.
 *
 * <p>The private directory's listing misses iNode27 (see {@link ListingOverrideFileSystem}), so the lookup by key
 * runs; it fails in a subclass, as no image fails that way.</p>
 */
public class HardLinkTargetLookupInterruptTest
{
    private static final CatalogNodeId REFERENCE = new CatalogNodeId(27);

    private File testFile;
    private FileDevice device;
    private HfsPlusFileSystem fs;
    private int cnidLookups;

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
        Thread.interrupted();
        device.close();
        testFile.delete();
    }

    @Test
    public void testClosedByInterruptStopsTheLookups()
    {
        ClosedByInterruptException interruption = new ClosedByInterruptException();
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> keyLookupFailing(interruption).find(REFERENCE, "arrest.txt", 28));

        assertThat(failure, is(not(instanceOf(MissingHardLinkTargetException.class))));
        assertThat(failure.getCause(), is(sameInstance(interruption)));
        assertThat("interrupt flag restored", Thread.currentThread().isInterrupted(), is(true));
        assertThat("lookup by CNID not tried", cnidLookups, is(0));
    }

    @Test
    public void testInterruptedIOExceptionWrappedInAFailureStopsTheLookups()
    {
        InterruptedIOException interruption = new InterruptedIOException("interrupted");
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> keyLookupFailing(new IOException("read failed", interruption)).find(REFERENCE, "arrest.txt", 28));

        assertThat(failure, is(not(instanceOf(MissingHardLinkTargetException.class))));
        assertThat(failure.getCause(), is(sameInstance(interruption)));
        assertThat(Thread.currentThread().isInterrupted(), is(true));
        assertThat(cnidLookups, is(0));
    }

    @Test
    public void testSocketTimeoutIsAFailedLookupNotAnInterruption()
    {
        // A SocketTimeoutException is an InterruptedIOException, but a read that timed out: the next lookup runs.
        HfsPlusEntry inode = keyLookupFailing(new IOException("read failed", new SocketTimeoutException("timed out")))
            .find(REFERENCE, "arrest.txt", 28);

        assertThat(inode.getName(), is("iNode27"));
        assertThat("interrupt flag not set", Thread.currentThread().isInterrupted(), is(false));
        assertThat(cnidLookups, is(1));
    }

    @Test
    public void testInterruptFlagSetDuringALookupThatFoundNothingStopsTheLookups()
    {
        // A failed listing reads as empty, so an interruption there shows only in the thread's interrupt flag.
        HardLinkTargetLookup lookup = new CountingLookup()
        {
            @Override
            LeafRecord findInDirectory(HfsPlusDirectory directory, CatalogNodeId linkReference)
            {
                Thread.currentThread().interrupt();
                return null;
            }
        };

        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> lookup.find(REFERENCE, "arrest.txt", 28));

        assertThat(failure, is(not(instanceOf(MissingHardLinkTargetException.class))));
        assertThat(Thread.currentThread().isInterrupted(), is(true));
        assertThat(cnidLookups, is(0));
    }

    @Test
    public void testUncheckedFailureOfTheLookupByKeyFallsBackToTheLookupByCnid()
    {
        HfsPlusEntry inode = keyLookupFailing(new ArrayIndexOutOfBoundsException(300))
            .find(REFERENCE, "arrest.txt", 28);

        assertThat(inode.getName(), is("iNode27"));
        assertThat(cnidLookups, is(1));
    }

    @Test
    public void testUncheckedFailureOfTheLookupByCnidIsTheRecordedFailure()
    {
        IllegalArgumentException odd = new IllegalArgumentException("odd record");
        HardLinkTargetLookup lookup = new CountingLookup()
        {
            @Override
            LeafRecord findByCnid(CatalogNodeId linkReference, HardLinkTargets.KeyLookup keyLookup)
            {
                throw odd;
            }
        };

        MissingHardLinkTargetException failure = assertThrows(MissingHardLinkTargetException.class,
            () -> lookup.find(new CatalogNodeId(99), "arrest.txt", 28));

        assertThat(failure.getCause(), is(instanceOf(IOException.class)));
        assertThat(failure.getCause().getCause(), is(sameInstance(odd)));
    }

    private HardLinkTargetLookup keyLookupFailing(Exception failure)
    {
        return new CountingLookup()
        {
            @Override
            LeafRecord findInDirectory(HfsPlusDirectory directory, CatalogNodeId linkReference) throws IOException
            {
                if (failure instanceof ClosedByInterruptException)
                {
                    // As a channel does: the thread was interrupted, and the channel closed.
                    Thread.currentThread().interrupt();
                }
                if (failure instanceof IOException)
                {
                    throw (IOException) failure;
                }
                throw (RuntimeException) failure;
            }
        };
    }

    /**
     * A lookup that counts its lookups by CNID.
     */
    private class CountingLookup extends HardLinkTargetLookup
    {
        CountingLookup()
        {
            super(fs, Kind.INODE);
        }

        @Override
        LeafRecord findByCnid(CatalogNodeId linkReference, HardLinkTargets.KeyLookup keyLookup) throws IOException
        {
            cnidLookups++;
            return super.findByCnid(linkReference, keyLookup);
        }
    }
}
