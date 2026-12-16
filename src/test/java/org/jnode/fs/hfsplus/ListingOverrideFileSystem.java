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
import java.util.Map;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FSEntry;
import org.jnode.fs.FileSystemException;
import org.jnode.fs.service.FileSystemService;

import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * An HFS+ file system whose private directories answer a lookup by name with a chosen entry, with none, or with a
 * chosen exception, instead of the entry in their listing, and count the lookups. Everything else, the directories'
 * CNIDs and the catalog included, is the real image.
 *
 * <p>It makes the cases that no image is known to show: a listing that misses a target the catalog still holds, or
 * that holds an entry of the wrong kind under the target's name.</p>
 */
final class ListingOverrideFileSystem extends HfsPlusFileSystem
{
    private final Map<String, HfsPlusEntry> overrides = new HashMap<>();
    private final Map<String, RuntimeException> failures = new HashMap<>();
    private final Map<String, Integer> lookups = new HashMap<>();
    private boolean unlisted;
    private boolean interruptNextListing;
    private HfsPlusDirectory privateData;
    private HfsPlusDirectory privateDirectoryData;

    ListingOverrideFileSystem(FileDevice device, FileSystemService fss) throws FileSystemException
    {
        super(device, true, fss.getFileSystemType(HfsPlusFileSystemType.ID));
        read();
    }

    /**
     * Makes the private directories answer a lookup of the name with the entry: {@code null} hides the name.
     */
    ListingOverrideFileSystem override(String name, HfsPlusEntry entry)
    {
        overrides.put(name, entry);
        return this;
    }

    /**
     * Makes the private directories fail a lookup of the name with the exception.
     */
    ListingOverrideFileSystem failing(String name, RuntimeException failure)
    {
        failures.put(name, failure);
        return this;
    }

    /**
     * Makes the private directories read as a listing that failed to load: every name is absent, and
     * {@link HfsPlusDirectory#isListed()} is {@code false}.
     */
    ListingOverrideFileSystem unlisted()
    {
        unlisted = true;
        return this;
    }

    /**
     * Makes the next lookup by name in an unlisted private directory interrupt the thread, as a load cut short by an
     * interruption does ({@link java.nio.channels.ClosedByInterruptException}, swallowed by the directory).
     */
    ListingOverrideFileSystem interruptingNextListing()
    {
        interruptNextListing = true;
        return this;
    }

    /**
     * @return how many times the private directories were asked for the name.
     */
    int lookups(String name)
    {
        return lookups.getOrDefault(name, 0);
    }

    @Override
    HfsPlusDirectory findPrivateDirectory(HardLinkTargets.Kind kind) throws IOException
    {
        if (kind == HardLinkTargets.Kind.INODE)
        {
            if (privateData == null)
            {
                privateData = overriding(PRIVATE_DATA);
            }
            return privateData;
        }
        if (privateDirectoryData == null)
        {
            privateDirectoryData = overriding(".HFS+ Private Directory Data\r");
        }
        return privateDirectoryData;
    }

    private HfsPlusDirectory overriding(String directoryName)
    {
        try
        {
            HfsPlusEntry entry = (HfsPlusEntry) getRootEntry().getDirectory().getEntry(directoryName);
            return new HfsPlusDirectory(entry)
            {
                @Override
                public FSEntry getEntry(String name) throws IOException
                {
                    lookups.merge(name, 1, Integer::sum);
                    if (failures.containsKey(name))
                    {
                        throw failures.get(name);
                    }
                    if (unlisted)
                    {
                        if (interruptNextListing)
                        {
                            interruptNextListing = false;
                            Thread.currentThread().interrupt();
                        }
                        return null;
                    }
                    // The real listing is loaded either way, so that isListed() tells whether it loaded.
                    FSEntry listed = super.getEntry(name);
                    return overrides.containsKey(name) ? overrides.get(name) : listed;
                }

                @Override
                boolean isListed()
                {
                    return !unlisted && super.isListed();
                }
            };
        }
        catch (IOException e)
        {
            throw new IllegalStateException(e);
        }
    }
}
