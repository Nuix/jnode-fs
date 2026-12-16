/*
 * $Id$
 *
 * Copyright (C) 2003-2015 JNode.org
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.jnode.driver.Device;
import org.jnode.fs.FSDirectory;
import org.jnode.fs.FSEntry;
import org.jnode.fs.FSFile;
import org.jnode.fs.FileSystem;
import org.jnode.fs.FileSystemException;
import org.jnode.fs.FileSystemType;
import org.jnode.fs.hfsplus.attributes.Attributes;
import org.jnode.fs.hfsplus.catalog.Catalog;
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.hfsplus.catalog.CatalogKey;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.compression.CompressedAttributeData;
import org.jnode.fs.hfsplus.compression.HfsPlusCompressionFactory;
import org.jnode.fs.hfsplus.extent.Extent;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.spi.AbstractFileSystem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class HfsPlusFileSystem extends AbstractFileSystem<HfsPlusEntry> {
    private static final Logger log = LoggerFactory.getLogger(HfsPlusFileSystem.class);

    /**
     * HFS volume header
     */
    private SuperBlock volumeHeader;

    /**
     * Catalog special file for this instance
     */
    private Catalog catalog;

    /**
     * The extent overflow file.
     */
    private Extent extentOverflow;

    /**
     * The attributes file.
     */
    private Attributes attributes;

    /**
     * The private directories looked for, per kind: the directory, or empty if the root has no folder of its name.
     * A lookup that failed is not remembered. The volume is assumed not to change while mounted (read-only use).
     */
    private final ConcurrentMap<HardLinkTargets.Kind, Optional<HfsPlusDirectory>> privateDirectories =
        new ConcurrentHashMap<>();

    /**
     * What the hard link lookups remember for the volume: missing targets (bounded) and failed private listings.
     */
    private final HardLinkLookupMemory hardLinkLookups = new HardLinkLookupMemory();

    /**
     * The map of registered compression types.
     */
    private Map<Long, HfsPlusCompressionFactory> registeredCompressionTypes =
        new LinkedHashMap<Long, HfsPlusCompressionFactory>(CompressedAttributeData.getDefaultTypes());

    /**
     * @param device
     * @param readOnly
     * @param type
     * @throws FileSystemException
     */
    public HfsPlusFileSystem(Device device, boolean readOnly, FileSystemType<? extends FileSystem<HfsPlusEntry>> type)
        throws FileSystemException {
        super(device, readOnly, type);
    }

    /**
     * @throws FileSystemException
     */
    public final void read() throws FileSystemException {
        volumeHeader = new SuperBlock(this, false);
        log.debug(volumeHeader.toString());
        if (!volumeHeader.isAttribute(SuperBlock.HFSPLUS_VOL_UNMNT_BIT) && !isReadOnly()) {
            log.info("{} Filesystem has not been cleanly unmounted, mounting it readonly", getDevice().getId());
            setReadOnly(true);
        }
        if (volumeHeader.isAttribute(SuperBlock.HFSPLUS_VOL_SOFTLOCK_BIT) && !isReadOnly()) {
            log.info("{} Filesystem is marked locked, mounting it readonly", getDevice().getId());
            setReadOnly(true);
        }
        if (volumeHeader.isAttribute(SuperBlock.HFSPLUS_VOL_JOURNALED_BIT) && !isReadOnly()) {
            log.info("{} Filesystem is journaled, write access is not supported. Mounting it readonly",
                    getDevice().getId());
            setReadOnly(true);
        }
        try {
            extentOverflow = new Extent(this);
        } catch (IOException e) {
            throw new FileSystemException(e);
        }
        try {
            catalog = new Catalog(this);
        } catch (IOException e) {
            throw new FileSystemException(e);
        }
        try {
            attributes = new Attributes(this);
        } catch (IOException e) {
            throw new FileSystemException(e);
        }
    }

    @Override
    protected final FSDirectory createDirectory(final FSEntry entry) throws IOException {
        return entry.getDirectory();
    }

    @Override
    protected final FSFile createFile(final FSEntry entry) throws IOException {
        return entry.getFile();
    }

    @Override
    public final HfsPlusEntry createRootEntry() throws IOException {
        log.debug("Create root entry.");
        LeafRecord record = catalog.getRecord(CatalogNodeId.HFSPLUS_POR_CNID);
        if (record != null) {
            return new HfsPlusEntry(this, null, "/", record);
        }
        log.error("Root entry : No record found.");
        return null;
    }

    public final long getFreeSpace() {
        return volumeHeader.getFreeBlocks() * volumeHeader.getBlockSize();
    }

    public final long getTotalSpace() {
        return volumeHeader.getTotalBlocks() * volumeHeader.getBlockSize();
    }

    public final long getUsableSpace() {
        return -1;
    }

    @Override
    public String getVolumeName() throws IOException {
        LeafRecord record = catalog.getRecord(CatalogNodeId.HFSPLUS_POR_CNID);
        return ((CatalogKey) record.getKey()).getNodeName().getUnicodeString();
    }

    public final Catalog getCatalog() {
        return catalog;
    }

    public final Extent getExtentOverflow() {
        return extentOverflow;
    }

    public final Attributes getAttributes() {
        return attributes;
    }

    public final SuperBlock getVolumeHeader() {
        return volumeHeader;
    }

    /**
     * Gets the HFS+ private data directory. Used by HFS+ to stored hard linked file data.
     *
     * <p>The directory is looked for by name in the root directory's listing, then by its key in the root folder
     * (also when the listing failed, or the root entry or its listing could not be read: changed in 2.0.4, where
     * 2.0.3 threw). The lookup by key finds the name {@code "\0\0\0\0HFS+ Private Data"} also on
     * a volume whose root folder's records span several leaf nodes: HFS+ sorts the NUL character after every other
     * character, so a second descent looks for it after the root folder's other names (see
     * {@link Catalog#getRecord(CatalogNodeId, HfsUnicodeString)}). The directory found is remembered for the volume,
     * and so is its absence once the root directory has been listed; a failure is not remembered, and a failed lookup
     * by key is logged once per volume.</p>
     *
     * @return the private data directory, or {@code null} if it has not been initialised on this volume, the root
     *     entry of its name is not a whole folder record, or the lookup by key failed or found nothing after the root
     *     directory could not be listed (those failures are logged).
     * @throws IllegalStateException if the root entry cannot be read and the lookup by key does not find the
     *     directory, or if the lookup is interrupted (the thread's interrupt flag is then set).
     * @throws NullPointerException if the volume has no root entry ({@link #getRootEntry()} returns {@code null}) and
     *     the lookup by key does not find the directory, as in version 2.0.3; another unchecked exception from a
     *     damaged root listing is thrown in the same case.
     */
    public HfsPlusDirectory getPrivateDataDirectory() {
        return privateDirectoryOrNull(HardLinkTargets.Kind.INODE);
    }

    /**
     * Gets the HFS+ private directory data directory. Used by HFS+ to stored hard linked directories.
     *
     * <p>The directory is looked for by name in the root directory's listing, then by its key in the root folder
     * (also when the listing failed, or the root entry or its listing could not be read: changed in 2.0.4, where
     * 2.0.3 threw). The directory found is remembered for the volume, and so is its absence once
     * the root directory has been listed; a failure is not remembered, and a failed lookup by key is logged once per
     * volume.</p>
     *
     * <p>Known limit: the lookup by key compares names in Java order, not with the case folding of HFS+, so when the
     * root folder's records span several leaf nodes it can miss {@code ".HFS+ Private Directory Data\r"} (for
     * example behind an index key that starts with a dot and a lowercase letter); see
     * {@link Catalog#getRecord(CatalogNodeId, HfsUnicodeString)}. It matters only when the root listing does not list
     * the directory or fails to load.</p>
     *
     * @return the private directory data directory, or {@code null} if it has not been initialised on this volume,
     *     the root entry of its name is not a whole folder record, or the lookup by key failed or found nothing after
     *     the root directory could not be listed (those failures are logged).
     * @throws IllegalStateException if the root entry cannot be read and the lookup by key does not find the
     *     directory, or if the lookup is interrupted (the thread's interrupt flag is then set).
     * @throws NullPointerException if the volume has no root entry ({@link #getRootEntry()} returns {@code null}) and
     *     the lookup by key does not find the directory, as in version 2.0.3; another unchecked exception from a
     *     damaged root listing is thrown in the same case.
     */
    public HfsPlusDirectory getPrivateDirectoryDataDirectory() {
        return privateDirectoryOrNull(HardLinkTargets.Kind.DIRECTORY);
    }

    /**
     * Finds a private directory for the public getters: an unknown answer reads as {@code null}, a failure to read
     * the root entry as an {@link IllegalStateException}.
     *
     * @param kind the kind of hard link target.
     * @return the private directory, or {@code null}.
     */
    private HfsPlusDirectory privateDirectoryOrNull(HardLinkTargets.Kind kind) {
        try {
            return findPrivateDirectory(kind);
        } catch (PrivateDirectoryUnknownException e) {
            return null;
        } catch (IOException e) {
            throw new IllegalStateException("Error getting " + kind.directoryName(), e);
        }
    }

    /**
     * Finds the private directory that holds one kind of hard link target, by its name in the root directory's
     * listing, or, if the listing has no entry of that name, failed to load, or could not be read (the root entry or
     * the listing threw), by its key (the root folder's CNID and its name): one descent of the catalog B-tree, two
     * for a name with a NUL character that the first does not find.
     * The lookup by key can miss the private directory data directory's name on a root folder that spans several leaf
     * nodes (see {@link #getPrivateDirectoryDataDirectory()}).
     * The directory found is remembered for the volume (thread-safe; the volume is assumed not to change), and so is
     * its absence once the root directory has been listed; a failure, and an absence when the listing failed or the
     * root could not be read, are not.
     *
     * @param kind the kind of hard link target.
     * @return the private directory, or {@code null} if the root has no folder of its name.
     * @throws IOException if the root entry cannot be read and the lookup by key does not find the directory (the
     *     key lookup's failure, if any, is suppressed in it); a {@link PrivateDirectoryUnknownException} if the lookup
     *     by key failed (logged once per volume and kind), or found nothing after the root directory could not be
     *     listed.
     * @throws RuntimeException on a damaged root folder when the lookup by key does not find the directory, for
     *     example a {@link NullPointerException} when there is no root entry; an {@link IllegalStateException} if the
     *     lookup is interrupted (the thread's interrupt flag is then set).
     */
    HfsPlusDirectory findPrivateDirectory(HardLinkTargets.Kind kind) throws IOException {
        Optional<HfsPlusDirectory> known = privateDirectories.get(kind);
        if (known != null) {
            return known.orElse(null);
        }

        HfsPlusDirectory rootDirectory = null;
        FSEntry privateEntry = null;
        boolean listed = false;
        Exception rootFailure = null;
        try {
            rootDirectory = getRootEntry().getDirectory();
            privateEntry = rootDirectory.getEntry(kind.directoryEntryName());
            // HfsPlusDirectory logs a listing that fails to load, and lists nothing.
            listed = rootDirectory.isListed();
        } catch (IOException | RuntimeException e) {
            // A damaged root: no root entry (a NullPointerException), or a root-level record that cannot be made into
            // an entry. The lookup by key may still find the private directory.
            HardLinkLookupFailures.stopIfInterrupted("the " + kind.directoryName(), e);
            rootFailure = e;
        }
        boolean byKey = privateEntry == null;
        if (byKey) {
            try {
                privateEntry = findInRootByKey(rootDirectory, kind);
            } catch (PrivateDirectoryUnknownException e) {
                throwRootFailure(rootFailure, e);
                throw e;
            }
        }
        HfsPlusDirectory found = isFolderRecord(privateEntry) ? (HfsPlusDirectory) privateEntry.getDirectory() : null;
        if (found == null) {
            // Not remembered as "not there": the root may read, or its listing load, on the next call.
            throwRootFailure(rootFailure, null);
            if (!listed) {
                throw new PrivateDirectoryUnknownException("The root directory could not be listed to find the " +
                    kind.directoryName() + ", and it was not found by key", null);
            }
        }
        if (found != null && byKey) {
            log.warn("The root directory " + (rootFailure != null ? "could not be read (" + rootFailure + ") to find"
                : listed ? "does not list" : "could not be listed to find") + " the " + kind.directoryName() +
                "; found by key");
        }
        Optional<HfsPlusDirectory> previous = privateDirectories.putIfAbsent(kind, Optional.ofNullable(found));
        return previous == null ? found : previous.orElse(null);
    }

    /**
     * Throws the failure to read the root directory, if there was one, with the failure of the lookup by key
     * suppressed, as {@link #findPrivateDirectory} threw it before the lookup by key was tried.
     *
     * @param rootFailure the failure to read the root directory or its listing, or {@code null}.
     * @param keyFailure the failure of the lookup by key, or {@code null}.
     */
    private static void throwRootFailure(Exception rootFailure, IOException keyFailure) throws IOException {
        if (rootFailure == null) {
            return;
        }
        if (keyFailure != null) {
            rootFailure.addSuppressed(keyFailure);
        }
        if (rootFailure instanceof IOException) {
            throw (IOException) rootFailure;
        }
        throw (RuntimeException) rootFailure;
    }

    /**
     * Looks a private directory up by its key in the root folder, when the root directory's listing does not list it.
     * A record that is not a folder record is not made into an entry: its data need not parse as an entry's.
     *
     * @param rootDirectory the root directory, the parent of the entry made, or {@code null} if the root entry could
     *     not be read.
     * @param kind the kind of hard link target.
     * @return the entry of the folder record with that key, or {@code null} if there is none.
     * @throws PrivateDirectoryUnknownException if the lookup failed: logged at warning level once per volume and kind,
     *     at debug level after that; it is not remembered, so the next call looks again.
     */
    private HfsPlusEntry findInRootByKey(HfsPlusDirectory rootDirectory, HardLinkTargets.Kind kind)
        throws PrivateDirectoryUnknownException {
        String name = kind.directoryEntryName();
        LeafRecord record;
        try {
            record = catalog.getRecord(CatalogNodeId.HFSPLUS_ROOT_CNID, new HfsUnicodeString(name));
        } catch (IOException e) {
            String message = "The root directory does not list the " + kind.directoryName() +
                ", and looking it up by key failed: " + e.getMessage();
            if (hardLinkLookups.rememberPrivateKeyLookupFailed(kind)) {
                log.warn(message + " (logged once for this volume)");
            } else {
                log.debug(message);
            }
            throw new PrivateDirectoryUnknownException("Error looking up the " + kind.directoryName() + " by key", e);
        }
        if (record == null || record.getType() != CatalogFolder.RECORD_TYPE_FOLDER) {
            return null;
        }
        return new HfsPlusEntry(this, rootDirectory, name, record);
    }

    /**
     * Whether there is a private directory is unknown: the lookup by key failed, or the root directory's listing
     * failed and the lookup by key found nothing; the failure was logged. It reads as "no private directory" through
     * the public getters, as before.
     */
    static final class PrivateDirectoryUnknownException extends IOException {
        private static final long serialVersionUID = 1L;

        PrivateDirectoryUnknownException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * @return what the hard link lookups remember for this volume.
     */
    HardLinkLookupMemory hardLinkLookups() {
        return hardLinkLookups;
    }

    /**
     * Checks whether a root entry named like a private directory is a whole folder record. On a damaged or hostile
     * volume it may be a file, even a directory hard link placeholder, whose lookup would need this private directory
     * again, or a folder record cut short (at the end of a damaged node), which cannot be made into a directory.
     *
     * @param entry the entry, or {@code null}.
     * @return {@code true} if the entry is a folder record at least {@link CatalogFolder#CATALOG_FOLDER_SIZE} bytes
     *     long.
     */
    private static boolean isFolderRecord(FSEntry entry) {
        if (!(entry instanceof HfsPlusEntry)) {
            return false;
        }
        LeafRecord record = ((HfsPlusEntry) entry).record;
        return record.getType() == CatalogFolder.RECORD_TYPE_FOLDER &&
            record.getData().length >= CatalogFolder.CATALOG_FOLDER_SIZE;
    }

    /**
     * Gets the map of register compression type factories.
     *
     * @return the map.
     */
    public Map<Long, HfsPlusCompressionFactory> getRegisteredCompressionTypes() {
        return registeredCompressionTypes;
    }

    /**
     * Create a new HFS+ file system.
     *
     * @param params creation parameters
     * @throws FileSystemException
     */
    public void create(HFSPlusParams params) throws FileSystemException {
        volumeHeader = new SuperBlock(this, true);
        try {
            params.initializeDefaultsValues(this);
            volumeHeader.create(params);
            log.debug("Volume header : \n" + volumeHeader.toString());
            long volumeBlockUsed = volumeHeader.getTotalBlocks() - volumeHeader.getFreeBlocks()
                - ((volumeHeader.getBlockSize() == 512) ? 2 : 1);
            // ---
            log.debug("Write allocation bitmap bits to disk.");
            writeAllocationFile((int) volumeBlockUsed);
            log.debug("Write Catalog to disk.");
            Catalog catalog = new Catalog(params, this);
            catalog.update();
            extentOverflow = new Extent(params);
            log.debug("Write volume header to disk.");
            volumeHeader.update();
            flush();
        } catch (IOException e) {
            throw new FileSystemException("Unable to create HFS+ filesystem", e);
        }
    }

    private void writeAllocationFile(int blockUsed) {
        @SuppressWarnings("unused")
        int bytes = blockUsed >> 3;
        @SuppressWarnings("unused")
        int bits = blockUsed & 0x0007;
        // FIXME ... this should be completed
    }
}
