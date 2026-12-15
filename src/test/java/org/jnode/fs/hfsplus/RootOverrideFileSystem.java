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

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FSEntry;
import org.jnode.fs.FileSystemException;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;

/**
 * An HFS+ file system whose root directory's lookups by name can hide a name, answer it with another record of the
 * image, or read as a listing that failed to load, and are counted. By default the real listing is loaded first, so
 * that {@link HfsPlusDirectory#isListed()} tells whether it loaded; everything else, the catalog included, is the real
 * image.
 *
 * <p>It makes the cases that no image is known to show: a root listing that misses an entry the catalog holds under
 * the root folder's key, that fails once and then loads, or that throws.</p>
 */
final class RootOverrideFileSystem extends HfsPlusFileSystem
{
    private final Set<String> hidden = new HashSet<>();
    private final Map<String, HfsPlusEntry> substitutes = new HashMap<>();
    private final Map<String, Integer> lookups = new HashMap<>();
    private final Map<String, CyclicBarrier> barriers = new HashMap<>();
    private int unlistedLookups;
    private int throwingLookups;
    private RuntimeException lookupFailure;
    private boolean readListing = true;
    private LeafRecord rootRecord;
    private HfsPlusEntry root;

    RootOverrideFileSystem(FileDevice device, FileSystemService fss) throws FileSystemException
    {
        super(device, true, fss.getFileSystemType(HfsPlusFileSystemType.ID));
        read();
    }

    /**
     * Hides the name from the root listing.
     */
    RootOverrideFileSystem hiding(String name)
    {
        hidden.add(name);
        return this;
    }

    /**
     * Makes the root listing answer the name with the record of the image keyed by another parent and name.
     */
    RootOverrideFileSystem substituting(String name, CatalogNodeId parent, String recordName) throws IOException
    {
        substitutes.put(name, new HfsPlusEntry(this, null, name,
            getCatalog().getRecord(parent, new HfsUnicodeString(recordName))));
        return this;
    }

    /**
     * Makes the root listing answer the name with a record made by the test, for example a truncated one.
     */
    RootOverrideFileSystem substituting(String name, LeafRecord record)
    {
        substitutes.put(name, new HfsPlusEntry(this, null, name, record));
        return this;
    }

    /**
     * Makes the next lookups by name in the root directory read as a listing that failed to load: nothing is found,
     * and {@link HfsPlusDirectory#isListed()} is {@code false}.
     */
    RootOverrideFileSystem unlistedFor(int count)
    {
        unlistedLookups = count;
        return this;
    }

    /**
     * Makes the next lookups by name in the root directory throw the exception, as a damaged root-level record does
     * (a truncated record fails with an {@link ArrayIndexOutOfBoundsException} when its entry is made).
     */
    RootOverrideFileSystem throwingFor(int count, RuntimeException failure)
    {
        throwingLookups = count;
        lookupFailure = failure;
        return this;
    }

    /**
     * Makes the root directory read as listed without loading its listing from the catalog: only the substitutes are
     * found.
     */
    RootOverrideFileSystem withoutTheRealListing()
    {
        readListing = false;
        return this;
    }

    /**
     * Makes the root folder's entry from a record read elsewhere, for a catalog damaged on the way to it.
     */
    RootOverrideFileSystem withRootRecord(LeafRecord rootFolderRecord)
    {
        rootRecord = rootFolderRecord;
        return this;
    }

    /**
     * Makes each lookup of the name wait at the barrier (up to ten seconds) before it reads the listing: with as many
     * parties as threads, every thread is past its own check of what the volume remembers before any of them goes on.
     * Lookups of the name are then not counted (they run on several threads).
     */
    RootOverrideFileSystem awaiting(String name, CyclicBarrier barrier)
    {
        barriers.put(name, barrier);
        return this;
    }

    /**
     * @return how many times the root directory was asked for the name.
     */
    int rootLookups(String name)
    {
        return lookups.getOrDefault(name, 0);
    }

    @Override
    public HfsPlusEntry getRootEntry() throws IOException
    {
        if (root == null)
        {
            LeafRecord record = rootRecord != null ? rootRecord : getCatalog().getRecord(CatalogNodeId.HFSPLUS_POR_CNID);
            root = new HfsPlusEntry(this, null, "/", record)
            {
                @Override
                public HfsPlusDirectory getDirectory()
                {
                    return overridingDirectory(this);
                }
            };
        }
        return root;
    }

    private HfsPlusDirectory overridingDirectory(HfsPlusEntry rootEntry)
    {
        return new HfsPlusDirectory(rootEntry)
        {
            private boolean unlisted;

            @Override
            public FSEntry getEntry(String name) throws IOException
            {
                if (barriers.containsKey(name))
                {
                    await(barriers.get(name));
                    return hidden.contains(name) ? null : super.getEntry(name);
                }
                lookups.merge(name, 1, Integer::sum);
                if (throwingLookups > 0)
                {
                    throwingLookups--;
                    throw lookupFailure;
                }
                unlisted = unlistedLookups > 0;
                if (unlisted)
                {
                    unlistedLookups--;
                    return null;
                }
                FSEntry listed = readListing ? super.getEntry(name) : null;
                if (substitutes.containsKey(name))
                {
                    return substitutes.get(name);
                }
                return hidden.contains(name) ? null : listed;
            }

            @Override
            boolean isListed()
            {
                return !unlisted && (!readListing || super.isListed());
            }
        };
    }

    private static void await(CyclicBarrier barrier) throws IOException
    {
        try
        {
            barrier.await(10, TimeUnit.SECONDS);
        }
        catch (InterruptedException | BrokenBarrierException | TimeoutException e)
        {
            throw new IOException("The threads did not meet at the barrier", e);
        }
    }
}
