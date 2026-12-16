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
import org.jnode.fs.hfsplus.catalog.Catalog;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.catalog.CatalogThread;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.util.BigEndian;

/**
 * The catalog lookups of a hard link's target that do not list the private data directories, used when the lookup
 * by name in their listing fails (see {@link HardLinkTargetLookup}).
 *
 * <ol>
 * <li>{@link #findInDirectory}: the record keyed by the private directory's CNID and the target's name, straight from
 * the catalog B-tree. It needs the private directory, but not the link reference number to be a CNID.</li>
 * <li>{@link #findByCnid}: on macOS 10.5 and later the link reference number of a hard link
 * ({@code permissions.special}) is the CNID of its target. The target's thread record, keyed by that CNID, gives its
 * parent folder and name, and those give its file or folder record. The record found is taken only if the thread
 * record and the record are of the expected kind, the name is exactly {@code iNode<n>} or {@code dir_<n>}, the
 * record has that CNID, and, when the private directory is known, the thread record's parent is a folder whose own
 * thread record puts it in the root folder under the private directory's name (the private directory, when its folder
 * record carries a damaged CNID), or the private directory's own CNID; otherwise it belongs to some other file or
 * folder and is not used. A thread record whose parent is the private directory's own CNID names the record that the
 * lookup by key read already: when that lookup did not fail, it adds nothing and is not read again. A target moved
 * out of a private directory that exists, into a user folder, is therefore not recovered.</li>
 * </ol>
 *
 * <p>On volumes older than macOS 10.5 the link reference number need not be a CNID, so a file link written then
 * (typed {@code hlnk}/{@code hfs+}, without the hard-link-chain flag) is looked up by key only, never by CNID (see
 * {@link HardLinkTargetLookup#findWithoutCnid}). No pre-10.5 image has been tested: such links are made in tests by
 * clearing the flag of a 10.5 link. A target that was renamed is not found by either lookup.</p>
 *
 * <p>The lookup by key is one descent of the catalog B-tree. The lookup by CNID is one descent (the thread record)
 * when the thread record names the known private directory as the parent and the lookup by key did not fail; otherwise
 * two (the thread record
 * and the record), plus one (the parent's thread record) when the private directory is known and the thread record
 * names another parent. Each runs only when the lookups before it have not found the target.</p>
 */
final class HardLinkTargets {

    /**
     * The kind of hard link target: an inode file or a directory.
     */
    enum Kind {
        /** The inode file {@code iNode<n>} of a file hard link, in the private data directory. */
        INODE("iNode", "\u0000\u0000\u0000\u0000HFS+ Private Data", "private data directory", "file",
            CatalogFile.RECORD_TYPE_FILE_THREAD, CatalogFile.RECORD_TYPE_FILE, CatalogFile.CATALOG_FILE_SIZE),

        /** The folder {@code dir_<n>} of a directory hard link, in the private directory data directory. */
        DIRECTORY("dir_", ".HFS+ Private Directory Data\r", "private directory data directory", "folder",
            CatalogFolder.RECORD_TYPE_FOLDER_THREAD, CatalogFolder.RECORD_TYPE_FOLDER,
            CatalogFolder.CATALOG_FOLDER_SIZE);

        private final String namePrefix;
        private final String directoryEntryName;
        private final String directoryName;
        private final String recordName;
        private final int threadType;
        private final int recordType;
        private final int recordSize;

        Kind(String namePrefix, String directoryEntryName, String directoryName, String recordName, int threadType,
             int recordType, int recordSize) {
            this.namePrefix = namePrefix;
            this.directoryEntryName = directoryEntryName;
            this.directoryName = directoryName;
            this.recordName = recordName;
            this.threadType = threadType;
            this.recordType = recordType;
            this.recordSize = recordSize;
        }

        /**
         * @return the name of the root folder entry of the private directory that holds this kind of target.
         */
        String directoryEntryName() {
            return directoryEntryName;
        }

        /**
         * @return the private directory that holds this kind of target, in words: "private data directory".
         */
        String directoryName() {
            return directoryName;
        }

        /**
         * @return the kind of record this kind of target is, in words: "file" or "folder".
         */
        String recordName() {
            return recordName;
        }

        /**
         * @return the target's name for a link reference number: {@code iNode<n>} or {@code dir_<n>}.
         */
        String nameFor(CatalogNodeId linkReference) {
            return namePrefix + linkReference.getId();
        }

        /**
         * @return whether the record is a whole record of this kind's file or folder type.
         */
        boolean matches(LeafRecord record) {
            return record != null && record.getType() == recordType && record.getData().length >= recordSize;
        }

        /**
         * Reads the CNID of a record that {@link #matches} this kind. A file record's file ID and a folder record's
         * folder ID are both 4 bytes at the same offset, read directly: this runs on every listed hard link target.
         *
         * @param record a whole file or folder record.
         * @return the record's CNID.
         */
        long cnidOf(LeafRecord record) {
            return BigEndian.getUInt32(record.getData(), CNID_OFFSET);
        }
    }

    /**
     * Whether the lookup by key in the private directory ({@link #findInDirectory}) gave an answer for this target
     * before the lookup by CNID: it read the record keyed by the private directory's CNID and the target's name, and
     * did not take it.
     */
    enum KeyLookup {
        /** The lookup by key ran and did not fail: its record need not be read again. */
        ANSWERED,
        /** The lookup by key did not run, or failed with an exception. */
        NOT_ANSWERED
    }

    /**
     * The offset of the CNID (file ID or folder ID) in a file or folder record.
     */
    static final int CNID_OFFSET = 8;

    private HardLinkTargets() {
    }

    /**
     * Finds a hard link target by its key: the private directory's CNID and the target's name.
     *
     * @param fs the file system.
     * @param kind the kind of target.
     * @param linkReference the link's reference number.
     * @param directory the private directory that should hold the target.
     * @return the file or folder record named {@code iNode<n>} or {@code dir_<n>} in the directory, of the kind's
     *     type, whatever its CNID; or {@code null} if there is none.
     * @throws IOException if the catalog cannot be read, or a node on the way is damaged.
     */
    static LeafRecord findInDirectory(HfsPlusFileSystem fs, Kind kind, CatalogNodeId linkReference,
                                      HfsPlusDirectory directory) throws IOException {
        LeafRecord record = fs.getCatalog().getRecord(directory.getFolderId(),
            new HfsUnicodeString(kind.nameFor(linkReference)));
        return kind.matches(record) ? record : null;
    }

    /**
     * Checks, by its thread record, whether a folder is a private directory of the kind: its parent is the root folder
     * and its name is exactly the private directory's name. This finds the private directory when its own folder
     * record carries a damaged CNID, so that the CNID of the private directory found by name is not the parent of the
     * target's thread record.
     *
     * @param catalog the catalog.
     * @param kind the kind of target.
     * @param folderId the CNID of the folder that the target's thread record names as its parent.
     * @return {@code true} if the folder's thread record is a folder thread record in the root folder under the
     *     private directory's name.
     * @throws IOException if the catalog cannot be read, a node on the way is damaged, or the folder's thread record
     *     is damaged.
     */
    private static boolean isPrivateDirectoryByThread(Catalog catalog, Kind kind, CatalogNodeId folderId)
        throws IOException {
        LeafRecord threadRecord = catalog.getRecord(folderId, new HfsUnicodeString(""));
        if (threadRecord == null || threadRecord.getType() != CatalogFolder.RECORD_TYPE_FOLDER_THREAD) {
            return false;
        }
        CatalogThread thread = parseThread(threadRecord, folderId);
        return thread.getParentId().getId() == CatalogNodeId.HFSPLUS_ROOT_CNID.getId() &&
            kind.directoryEntryName().equals(thread.getNodeName().getUnicodeString());
    }

    /**
     * Parses a thread record.
     *
     * @param threadRecord the thread record.
     * @param cnid the CNID it was looked up by, for the message.
     * @return the thread record's parent and name.
     * @throws IOException if the record is damaged (too short, or a name length past its end or over the limit).
     */
    private static CatalogThread parseThread(LeafRecord threadRecord, CatalogNodeId cnid) throws IOException {
        try {
            return new CatalogThread(threadRecord.getData());
        } catch (IllegalArgumentException e) {
            throw new IOException("The thread record for CNID " + cnid.getId() + " is damaged", e);
        }
    }

    /**
     * Finds a hard link target by its CNID, through its thread record.
     *
     * @param fs the file system.
     * @param kind the kind of target.
     * @param linkReference the link's reference number, taken as the target's CNID.
     * @param privateDirectory the private directory of the kind, or {@code null} if it is not known: then the thread
     *     record's parent is not checked. When it is known, a thread record whose parent is another folder is taken
     *     only if that folder's thread record puts it in the root folder under the private directory's name (the
     *     private directory, when its folder record carries a damaged CNID).
     * @param keyLookup {@link KeyLookup#ANSWERED} if the lookup by key in the known private directory ran without
     *     failing: then a thread record whose parent is the private directory's CNID names the record that lookup
     *     read and did not take, and {@code null} is returned without reading it again.
     * @return the file or folder record with CNID {@code linkReference}, named {@code iNode<n>} or {@code dir_<n>}, of
     *     the kind's type, found through a thread record of the kind's type. It is taken when the private directory is
     *     not known, whatever folder the thread record names as its parent (on a crafted volume, possibly an ancestor
     *     of the link); and, when the private directory is known, if that parent is a folder other than the private
     *     directory's CNID that its own thread record puts in the root folder under the private directory's name, or
     *     is the private directory's CNID and {@code keyLookup} is {@link KeyLookup#NOT_ANSWERED}. {@code null} if
     *     there is none, or the record is the one the lookup by key already read.
     * @throws IOException if the catalog cannot be read, a node on the way is damaged, or the thread record for the
     *     CNID, or that of its parent folder when it is looked up, is damaged (its name does not fit it).
     */
    static LeafRecord findByCnid(HfsPlusFileSystem fs, Kind kind, CatalogNodeId linkReference,
                                 HfsPlusDirectory privateDirectory, KeyLookup keyLookup) throws IOException {
        Catalog catalog = fs.getCatalog();
        LeafRecord threadRecord = catalog.getRecord(linkReference, new HfsUnicodeString(""));
        if (threadRecord == null || threadRecord.getType() != kind.threadType) {
            return null;
        }

        CatalogThread thread = parseThread(threadRecord, linkReference);
        if (!kind.nameFor(linkReference).equals(thread.getNodeName().getUnicodeString())) {
            return null;
        }
        boolean inPrivateDirectory =
            privateDirectory != null && thread.getParentId().getId() == privateDirectory.getFolderId().getId();
        if (inPrivateDirectory && keyLookup == KeyLookup.ANSWERED) {
            // The record's key is the private directory's CNID and the target's name: the key the lookup by key read,
            // and did not take. Reading it again would only repeat that descent.
            return null;
        }
        if (privateDirectory != null && !inPrivateDirectory &&
            !isPrivateDirectoryByThread(catalog, kind, thread.getParentId())) {
            // The private directory is known and the record is elsewhere: a target moved out of it is not taken.
            return null;
        }

        LeafRecord record = catalog.getRecord(thread.getParentId(), thread.getNodeName());
        if (!kind.matches(record) || kind.cnidOf(record) != linkReference.getId()) {
            return null;
        }
        return record;
    }
}
