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
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;

/**
 * A directory's listing loaded by one thread while another thread's load of the same {@link HfsPlusDirectory} fails
 * (decided 2026-12-15, BD16): the failed load does not overwrite the loaded listing, so the directory stays listed. The
 * private directories' instances are shared by every thread's hard link lookups, and one failed load would otherwise
 * make the volume read them as unlisted.
 *
 * <p>The failing thread's first read of the device waits until the other thread has loaded the listing, then fails.</p>
 */
public class HfsPlusDirectoryConcurrentLoadTest
{
    @Test
    public void testFailedLoadDoesNotOverwriteALoadedListing() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (GatedDevice device = new GatedDevice(testFile))
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            HfsPlusDirectory root = (HfsPlusDirectory) fs.getRootEntry().getDirectory();

            Thread failing = new Thread(() -> {
                device.failReadsOf(Thread.currentThread());
                try
                {
                    root.getEntry("arrest.txt");
                }
                catch (IOException e)
                {
                    throw new IllegalStateException(e);
                }
            });
            failing.start();
            assertThat("the failing load started", device.entered.await(10, TimeUnit.SECONDS), is(true));

            assertThat(root.getEntry("arrest.txt"), is(notNullValue()));
            assertThat(root.isListed(), is(true));
            device.release.countDown();
            failing.join(10_000);

            assertThat("the failed load did not overwrite the listing", root.isListed(), is(true));
            assertThat(root.getEntry("arrest.txt"), is(notNullValue()));
        }
        finally
        {
            testFile.delete();
        }
    }

    /**
     * A device whose first read by one thread waits for {@link #release}, then fails.
     */
    private static final class GatedDevice extends FileDevice
    {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private volatile Thread failing;

        GatedDevice(File file) throws IOException
        {
            super(file, "r");
        }

        void failReadsOf(Thread thread)
        {
            failing = thread;
        }

        @Override
        public void read(long devOffset, ByteBuffer dest) throws IOException
        {
            if (Thread.currentThread() == failing)
            {
                entered.countDown();
                try
                {
                    release.await(10, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                throw new IOException("The load fails");
            }
            super.read(devOffset, dest);
        }
    }
}
