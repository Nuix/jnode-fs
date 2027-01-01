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

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import org.jnode.fs.FSDirectory;
import org.jnode.fs.FSDirectoryId;
import org.jnode.fs.FSEntry;
import org.jnode.fs.ReadOnlyFileSystemException;
import org.jnode.fs.hfsplus.catalog.Catalog;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.hfsplus.catalog.CatalogKey;
import org.jnode.fs.hfsplus.catalog.CatalogLeafNode;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.spi.FSEntryTable;
import org.jnode.fs.util.Interruptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.MarkerFactory;

public class HfsPlusDirectory implements FSDirectory, FSDirectoryId {

    private static final Logger log = LoggerFactory.getLogger(HfsPlusDirectory.class);

    /**
     * The directory entry
     */
    private HfsPlusEntry entry;

    /**
     * Table of entries of our parent. Volatile: the private directories' instances are shared by the hard link lookups
     * of every thread (see {@link HfsPlusFileSystem#findPrivateDirectory}), and a table is written whole, after it is
     * built, so a thread sees either no table or a complete one. A failed load does not write it, so it never undoes
     * a load by another thread.
     */
    private volatile FSEntryTable entries;

    /**
     * The catalog directory record
     */
    private CatalogFolder folder;

    /**
     * The hardlink directory which contains the actual directory contents if this directory is a hard link.
     */
    private volatile CatalogFolder hardLinkFolder;

    public HfsPlusDirectory(HfsPlusEntry entry) {
        this.entry = entry;
        this.folder = new CatalogFolder(entry.getData());
        this.entries = FSEntryTable.EMPTY_TABLE;
    }

    @Override
    public FSEntry addDirectory(String name) throws IOException {
        if (getFileSystem().isReadOnly()) {
            throw new ReadOnlyFileSystemException();
        }

        if (getEntry(name) != null) {
            throw new IOException("File or Directory already exists : " + name);
        }
        FSEntry newEntry = createDirectoryEntry(name);
        setFreeEntry(newEntry);
        log.debug("Directory " + name + " added");
        return newEntry;
    }

    @Override
    public FSEntry addFile(String name) throws IOException {
        if (getFileSystem().isReadOnly()) {
            throw new ReadOnlyFileSystemException();
        }
        if (getEntry(name) != null) {
            throw new IOException("File or directory already exists: " + name);
        }
        FSEntry newEntry = createFileEntry(name);
        setFreeEntry(newEntry);

        return newEntry;
    }

    private FSEntry createFileEntry(final String name) throws IOException {
        //TODO implements this method.
        /*
         * if (fs.isReadOnly()) { throw new ReadOnlyFileSystemException(); }
         * Catalog catalog = fs.getCatalog(); SuperBlock volumeHeader =
         * ((HfsPlusFileSystem) getFileSystem()).getVolumeHeader(); LeafRecord
         * fileRecord = catalog.createNode(name, this.folder .getFolderId(), new
         * CatalogNodeId(volumeHeader.getNextCatalogId()),
         * CatalogFile.RECORD_TYPE_FILE);
         * 
         * HFSPlusEntry newEntry = new HFSPlusFile(fs, this, name,
         * folderRecord); newEntry.setDirty();
         * volumeHeader.setFileCount(volumeHeader.getFileCount() + 1);
         * log.debug("New volume header :\n" + volumeHeader.toString());
         */

        return null;
    }

    @Override
    public void flush() throws IOException {
        if (getFileSystem().isReadOnly()) {
            throw new ReadOnlyFileSystemException();
        }
        boolean flushEntries = isEntriesLoaded() && entries.isDirty();
        if (entry.isDirty() || flushEntries) {
            writeEntries(entries);
            // entries.resetDirty();
            entry.resetDirty();
        }
        log.debug("Directory flushed.");
    }

    /**
     * Gets an entry of this directory by name; for a directory hard link, an entry of its target.
     *
     * @throws MissingHardLinkTargetException if this is a directory hard link whose target cannot be found (see
     *     {@link #getHardLinkFolder()}); an {@link IllegalStateException}, not an {@link IOException}.
     */
    @Override
    public FSEntry getEntry(String name) throws IOException {
        checkEntriesLoaded();
        return entries.get(name);
    }

    /**
     * Gets an entry of this directory by ID; for a directory hard link, an entry of its target.
     *
     * @throws MissingHardLinkTargetException if this is a directory hard link whose target cannot be found (see
     *     {@link #getHardLinkFolder()}); an {@link IllegalStateException}, not an {@link IOException}.
     */
    @Override
    public FSEntry getEntryById(String id) throws IOException {
        checkEntriesLoaded();
        return entries.getById(id);
    }

    @Override
    public String getDirectoryId() {
        return Long.toString(folder.getFolderId().getId());
    }

    /**
     * @return the folder's CNID.
     */
    CatalogNodeId getFolderId() {
        return folder.getFolderId();
    }

    /**
     * Lists this directory; for a directory hard link, its target. A directory hard link placeholder without the
     * hard-link-chain flag lists as an empty directory (see {@link #getHardLinkFolder()}).
     *
     * @throws MissingHardLinkTargetException if this is a directory hard link whose target cannot be found (see
     *     {@link #getHardLinkFolder()}); an {@link IllegalStateException}, not an {@link IOException}.
     */
    @Override
    public Iterator<? extends FSEntry> iterator() throws IOException {
        checkEntriesLoaded();
        return entries.iterator();
    }

    public int rename(String oldName, String newName) {
        return entries.rename(oldName, newName);
    }

    @Override
    public void remove(String name) throws IOException {
        if (getFileSystem().isReadOnly()) {
            throw new ReadOnlyFileSystemException();
        }
        if (entries.remove(name) >= 0) {
            entry.setDirty();
            flush();
        } else {
            throw new FileNotFoundException(name);
        }
    }

    // Helper methods

    /**
     * BE CAREFULL : don't call this method from the constructor of this class
     * because it call the method readEntries of the child classes that are not
     * yet initialized (constructed).
     *
     * <p>A load that fails is logged, and the directory reads as empty until a later call loads it.</p>
     *
     * @throws IOException if the load was interrupted (see {@link Interruptions#isInterrupted}); the thread's interrupt
     *     flag is then set.
     */
    protected final void checkEntriesLoaded() throws IOException {
        if (!isEntriesLoaded()) {
            log.debug("checkEntriesLoaded : loading");
            try {
                if (entry.getAccessRights().canRead()) {
                    FSEntryTable loaded = readEntries();
                    entries = loaded;
                    log.debug("Load " + loaded.size() + " entrie(s).");
                } else {
                    // The table is left as it is: still EMPTY_TABLE, so the next call retries, unless another thread
                    // loaded it meanwhile.
                    log.debug("checkEntriesLoaded : can't read, using EMPTY_TABLE");
                }
                entry.resetDirty();
            } catch (IOException e) {
                if (Interruptions.isInterrupted(e)) {
                    // Not an empty directory: the load was cut short. The table stays EMPTY_TABLE, so the next call
                    // retries.
                    Thread.currentThread().interrupt();
                    throw e;
                }
                Marker fatal = MarkerFactory.getMarker("FATAL");
                log.error(fatal, "unable to read directory entries", e);
                // The table is left as it is: still EMPTY_TABLE, so the next call retries. A table another thread
                // loaded meanwhile is not overwritten: a private directory's instance is shared by every thread.
            }
        }
    }

    /**
     * @return whether the entries were loaded: {@code false} if the last load failed or was not allowed, so that the
     *     directory reads as empty.
     */
    boolean isListed() {
        return isEntriesLoaded();
    }

    /**
     * Have we already loaded our entries from device ?
     *
     * @return if the entries are already loaded from the device
     */
    private boolean isEntriesLoaded() {
        return (entries != FSEntryTable.EMPTY_TABLE);
    }

    /**
     * @return read all entries link to the current directory in the file system.
     * @throws IOException
     */
    private FSEntryTable readEntries() throws IOException {
        List<FSEntry> pathList = new LinkedList<FSEntry>();
        HfsPlusFileSystem fs = getFileSystem();
        if (fs.getVolumeHeader().getFolderCount() > 0) {
            List<LeafRecord> records;

            if ((folder.getFlags() & CatalogFile.FLAGS_HARDLINK_CHAIN) != 0) {
                records = fs.getCatalog().getRecords(getHardLinkFolder().getFolderId());
            } else {
                records = fs.getCatalog().getRecords(folder.getFolderId());
            }

            for (LeafRecord rec : records) {
                if (rec.getType() == CatalogFolder.RECORD_TYPE_FOLDER ||
                    rec.getType() == CatalogFile.RECORD_TYPE_FILE) {
                    String name = ((CatalogKey) rec.getKey()).getNodeName().getUnicodeString();
                    HfsPlusEntry e = new HfsPlusEntry(fs, this, name, rec);
                    pathList.add(e);
                }
            }
        }
        return new FSEntryTable(getFileSystem(), pathList);
    }

    /**
     * Gets the hard link folder associated with this HFS+ folder: the folder {@code dir_<n>} that holds the contents of
     * a directory hard link, where {@code n} is the link's reference number ({@code permissions.special}).
     *
     * <p>The folder is looked up by name in the private directory data directory's listing, then by its key in the
     * private directory data directory, then by its CNID; a lookup takes only a folder record, and never one with the
     * link's own CNID. How, and the known limits shared with file hard links, are in
     * {@link MissingHardLinkTargetException}.</p>
     *
     * <p>Known limits, besides those in {@link MissingHardLinkTargetException}:</p>
     * <ul>
     * <li>a directory hard link placeholder ({@code fdrp}/{@code MACS}) without the hard-link-chain flag is not taken
     * as a link, so it lists as an empty directory (unchanged from version 2.0.3);</li>
     * <li>a walk of the tree that follows directory hard links can loop on a crafted volume, whether or not there is a
     * private directory data directory: a folder {@code dir_<n>} can contain a link to {@code n}, and with no
     * private directory data directory the folder found by CNID is not checked to be anywhere in particular (it can
     * be an ancestor of the link). A caller that walks the tree should keep the CNIDs of the folders it has entered
     * and not enter one again.</li>
     * </ul>
     *
     * <p>Changed in 2.0.4: an ordinary folder (a folder record) returns itself, where version 2.0.3 threw "Folder is
     * not hard linked", or returned {@code null} on a volume without a private directory data directory; a directory
     * hard link on such a volume is looked up by CNID, or throws {@link MissingHardLinkTargetException}, where 2.0.3
     * returned {@code null}. A placeholder without the hard-link-chain flag still returns {@code null} on such a
     * volume, and throws "Folder is not hard linked" on any other, as in 2.0.3.</p>
     *
     * @return the hardlink folder; this folder if it is not a link: it is a folder record (a directory hard link is
     *     a file record), or its catalog key puts it in the private directory data directory; or {@code null} for a
     *     directory hard link placeholder without the hard-link-chain flag on a volume where no private directory
     *     data directory is found.
     * @throws IllegalStateException "Folder is not hard linked" if this is a file record (a directory hard link
     *     placeholder), not in the private directory data directory, that lacks the hard-link-chain flag, on a volume
     *     with a private directory data directory; or, with the interruption as its cause, if the lookup is interrupted
     *     (the thread's interrupt flag is then set).
     * @throws MissingHardLinkTargetException if no lookup finds the target, including when the catalog cannot be
     *     read or is damaged on the way, or the root directory cannot be read to find the private directory data
     *     directory (then it has a cause). It is an {@link IllegalStateException}, not an {@link IOException}.
     */
    public CatalogFolder getHardLinkFolder() {
        CatalogFolder cached = hardLinkFolder;
        if (cached != null) {
            return cached;
        }
        if (entry.record.getType() == CatalogFolder.RECORD_TYPE_FOLDER) {
            // A target is a folder record and a link is a file record: a target reached by any path lists itself.
            return folder;
        }

        HardLinkTargetLookup lookup = new HardLinkTargetLookup(getFileSystem(), HardLinkTargets.Kind.DIRECTORY);
        HfsPlusDirectory privateDirectoryDataDirectory = lookup.privateDirectory();
        if (privateDirectoryDataDirectory != null && entry.isIn(privateDirectoryDataDirectory)) {
            // This directory is already under the private directory data directory, so it should be the root in the
            // hardlink chain.
            return folder;
        }

        int flags = folder.getFlags();
        if ((flags & CatalogFile.FLAGS_HARDLINK_CHAIN) == 0) {
            // As in version 2.0.3: null without a private directory data directory, otherwise not a link.
            if (privateDirectoryDataDirectory == null) {
                return null;
            }
            throw new IllegalStateException("Folder is not hard linked");
        }

        // Lookup the CNID for the root of the hardlink chain
        CatalogNodeId hardLinkRoot = new CatalogNodeId(folder.getPermissions().getSpecial());
        HfsPlusEntry targetEntry = lookup.find(hardLinkRoot, entry.getName(), folder.getFolderId().getId());

        CatalogFolder target = new CatalogFolder(targetEntry.getData());
        hardLinkFolder = target;
        return target;
    }

    private void writeEntries(final FSEntryTable entries) throws IOException {
        // TODO Auto-generated method stub
    }

    /**
     * @param name The name of the entry.
     * @return Return the newly created entry.
     * @throws IOException if problem occurs during catalog node creation or if system is read-only.
     */
    private FSEntry createDirectoryEntry(final String name) throws IOException {
        if (getFileSystem().isReadOnly()) {
            throw new ReadOnlyFileSystemException();
        }
        Catalog catalog = getFileSystem().getCatalog();
        SuperBlock volumeHeader = getFileSystem().getVolumeHeader();
        CatalogLeafNode node =
            catalog.createNode(name, this.folder.getFolderId(),
                new CatalogNodeId(volumeHeader.getNextCatalogId()),
                CatalogFolder.RECORD_TYPE_FOLDER_THREAD);
        folder.incrementValence();

        HfsPlusEntry newEntry = new HfsPlusEntry(getFileSystem(), this, name, node.getNodeRecord(0));
        newEntry.setDirty();
        volumeHeader.incrementFolderCount();
        log.debug("New volume header :\n" + volumeHeader.toString());
        volumeHeader.update();

        return newEntry;
    }

    /**
     * Find a free entry and set it with the given entry
     *
     * @param newEntry
     * @throws IOException
     */
    private void setFreeEntry(FSEntry newEntry) throws IOException {
        checkEntriesLoaded();
        if (entries.setFreeEntry(newEntry) >= 0) {
            log.debug("setFreeEntry: free entry found !");
            entry.setDirty();
            flush();
        }
    }

    @Override
    public boolean isValid() {
        return entry.isValid();
    }

    @Override
    public HfsPlusFileSystem getFileSystem() {
        return (HfsPlusFileSystem) entry.getFileSystem();
    }
}
