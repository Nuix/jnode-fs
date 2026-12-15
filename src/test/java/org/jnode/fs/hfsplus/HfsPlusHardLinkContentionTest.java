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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FSFile;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.service.FileSystemService;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.sameInstance;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;
import static org.junit.Assert.assertThrows;

/**
 * Hard link lookups of one volume from several threads at once, on a real image with one good link
 * ({@code arrest.txt}) and one broken link ({@code diapers.txt}, given a reference number with no inode): every thread
 * reads the same content and gets the same exception, the missing target is remembered once, and every thread gets
 * the one private data directory instance the volume keeps.
 *
 * <p>The threads start together from a latch, on fresh {@link HfsPlusFile} instances. Each first asks for the private
 * data directory, and the root directory's lookup of its name waits until every thread is there (see
 * {@link RootOverrideFileSystem#awaiting}), so that every thread finds the volume remembering no private data
 * directory yet and all but one lose the race to remember theirs.</p>
 */
public class HfsPlusHardLinkContentionTest
{
    private static final int THREADS = 8;
    private static final long NO_SUCH_INODE = 0x7fff0000L;

    @Test
    public void testConcurrentLookupsAgree() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordField("diapers.txt", CatalogFile.RECORD_TYPE_FILE, HfsPlusImageEditor.SPECIAL_OFFSET,
                NO_SUCH_INODE)
            .save();
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try (FileDevice device = new SynchronizedDevice(testFile))
        {
            RootOverrideFileSystem fs = new RootOverrideFileSystem(device, fss)
                .awaiting(PRIVATE_DATA, new CyclicBarrier(THREADS));
            HfsPlusEntry good = (HfsPlusEntry) fs.getRootEntry().getDirectory().getEntry("arrest.txt");
            HfsPlusEntry broken = (HfsPlusEntry) fs.getRootEntry().getDirectory().getEntry("diapers.txt");

            CountDownLatch start = new CountDownLatch(1);
            List<Future<Outcome>> outcomes = new ArrayList<>();
            for (int i = 0; i < THREADS; i++)
            {
                outcomes.add(pool.submit(() -> {
                    start.await();
                    HfsPlusDirectory privateData = fs.getPrivateDataDirectory();
                    byte[] content = read(new HfsPlusFile(good));
                    String failure = assertThrows(MissingHardLinkTargetException.class,
                        () -> new HfsPlusFile(broken).getLength()).getMessage();
                    return new Outcome(privateData, content, failure);
                }));
            }
            start.countDown();
            List<Outcome> results = new ArrayList<>();
            for (Future<Outcome> future : outcomes)
            {
                results.add(future.get(30, TimeUnit.SECONDS));
            }

            // Asked only now: the volume remembers it, so the root directory is not asked again.
            HfsPlusDirectory privateData = fs.getPrivateDataDirectory();
            byte[] expected = read(privateData.getEntry("iNode27").getFile());
            assertThat(expected.length, is(1933));
            Outcome first = results.get(0);
            for (Outcome outcome : results)
            {
                assertThat("one private data directory instance", outcome.privateData, is(sameInstance(privateData)));
                assertThat(outcome.content, is(expected));
                assertThat(outcome.failure, is(first.failure));
            }
            assertThat("remembered once", fs.hardLinkLookups().missingTargetCount(), is(1));
        }
        finally
        {
            pool.shutdownNow();
            testFile.delete();
        }
    }

    private static byte[] read(FSFile file) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate((int) file.getLength());
        file.read(0, buffer);
        return buffer.array();
    }

    /**
     * A device that reads for one thread at a time: the test's {@link FileDevice} seeks and reads a shared file.
     */
    private static final class SynchronizedDevice extends FileDevice
    {
        SynchronizedDevice(File file) throws IOException
        {
            super(file, "r");
        }

        @Override
        public synchronized void read(long devOffset, ByteBuffer dest) throws IOException
        {
            super.read(devOffset, dest);
        }
    }

    private static final class Outcome
    {
        private final HfsPlusDirectory privateData;
        private final byte[] content;
        private final String failure;

        private Outcome(HfsPlusDirectory privateData, byte[] content, String failure)
        {
            this.privateData = privateData;
            this.content = content;
            this.failure = failure;
        }
    }
}
