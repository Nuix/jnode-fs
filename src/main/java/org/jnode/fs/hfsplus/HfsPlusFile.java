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
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.jnode.fs.FSFile;
import org.jnode.fs.FSFileSlackSpace;
import org.jnode.fs.FSFileStreams;
import org.jnode.fs.FileSystem;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.compression.CompressedAttributeData;
import org.jnode.fs.hfsplus.compression.DecmpfsDiskHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class HfsPlusFile implements FSFile, FSFileSlackSpace, FSFileStreams {

    private static final Logger log = LoggerFactory.getLogger(HfsPlusFile.class);

    /**
     * The associated entry.
     */
    private final HfsPlusEntry entry;

    /**
     * The associated catalog file.
     */
    private final CatalogFile file;

    /**
     * The hardlink file which contains the actual file data if this file is a hard link.
     */
    private volatile HfsPlusFile hardLinkFile;

    /**
     * Whether this file is the inode of a hard link, as returned by {@link #getHardLinkFile()}: its data is its own.
     */
    private final boolean hardLinkTarget;

    /**
     * Whether no inode was found for this file and it reads its own data: flagged but not typed as a hard link (none
     * found, a lookup failed, or there is no private data directory), or typed as one with content of its own (a
     * non-empty data fork, or compressed content). It is not looked up again by this instance.
     */
    private volatile boolean targetUnresolved;

    /**
     * The attribute which contains the compressed file data if this file is compressed.
     */
    private final AtomicReference<CompressedAttributeData> compressedData =
        new AtomicReference<CompressedAttributeData>();

    public HfsPlusFile(HfsPlusEntry entry) {
        this(entry, false);
    }

    /**
     * @param entry the entry.
     * @param hardLinkTarget whether the entry is the inode of a hard link, found by {@link #getHardLinkFile()}.
     */
    private HfsPlusFile(HfsPlusEntry entry, boolean hardLinkTarget) {
        this.file = new CatalogFile(entry.getData());
        this.entry = entry;
        this.hardLinkTarget = hardLinkTarget;
    }

    /**
     * Gets the associated entry.
     *
     * @return the entry.
     */
    public HfsPlusEntry getEntry() {
        return entry;
    }

    @Override
    public void flush() throws IOException {

    }

    /**
     * Gets the length of the file's data: for a hard link, the length of its inode's data.
     *
     * @return the length in bytes.
     * @throws MissingHardLinkTargetException if the file is a hard link whose inode cannot be found (see
     *     {@link #getHardLinkFile()}); an {@link IllegalStateException}, not an {@link IOException}.
     */
    @Override
    public final long getLength() {
        if (isHardLinked()) {
            return getHardLinkFile().getLength();
        } else if (isCompressed()) {
            return getCompressedData().getSize();
        } else {
            return file.getDatas().getTotalSize();
        }
    }

    @Override
    public void setLength(final long length) throws IOException {
        // TODO Auto-generated method stub
    }

    /**
     * Reads the file's data: for a hard link, its inode's data.
     *
     * @param fileOffset the offset to read from.
     * @param dest the buffer to read into.
     * @throws IOException if the data cannot be read.
     * @throws MissingHardLinkTargetException if the file is a hard link whose inode cannot be found (see
     *     {@link #getHardLinkFile()}); an {@link IllegalStateException}, not an {@link IOException}.
     */
    @Override
    public final void read(final long fileOffset, final ByteBuffer dest) throws IOException {
        HfsPlusFileSystem fs = getFileSystem();

        if (isHardLinked()) {
            getHardLinkFile().read(fileOffset, dest);
        } else if (isCompressed()) {
            getCompressedData().read(fs, fileOffset, dest);
        } else {
            file.getDatas().read(fs, fileOffset, dest);
        }
    }

    @Override
    public void write(final long fileOffset, final ByteBuffer src) throws IOException {
        // TODO Auto-generated method stub

    }

    /**
     * Checks whether the file has the hard-link flag set.
     *
     * @return {@code true} if the flag is set.
     */
    private boolean hasHardLinkFlag() {
        int flags = file.getFlags();
        return (flags & CatalogFile.FLAGS_HARDLINK_CHAIN) != 0;
    }

    /**
     * Checks whether the file is a hard-link.
     *
     * <p>Known limits are those of {@link #getHardLinkFile()}.</p>
     *
     * @return {@code true} if a hard-link: the hard-link-chain flag is set, or the file is typed as a hard link file
     *     ({@code hlnk}/{@code hfs+}; with or without the flag, as written before macOS 10.5), and
     *     {@link #getHardLinkFile()} finds an inode. {@code false} when no inode is found and the file reads its own
     *     data (see {@link #isHardLinkTargetUnresolved()}).
     * @throws MissingHardLinkTargetException if the file is typed as a hard link file, has no content of its own (an
     *     empty data fork, not compressed), and its inode cannot be found (see {@link #getHardLinkFile()}). Not an
     *     {@link IOException}.
     * @throws IllegalStateException with the interruption as its cause, if the lookup is interrupted (the thread's
     *     interrupt flag is then set); see {@link #getHardLinkFile()}.
     */
    public boolean isHardLinked() {
        return (hasHardLinkFlag() || hasHardLinkFileType()) && getHardLinkFile() != null;
    }

    /**
     * Checks whether the file is compressed.
     *
     * @return {@code true} if compressed.
     */
    public boolean isCompressed() {
        int ownerFlags = file.getPermissions().getOwnerFlags();
        return (ownerFlags & HfsPlusBSDInfo.USER_FLAG_COMPRESSED) != 0 && getCompressedData() != null;
    }

    /**
     * Gets the compressed data for this file.
     *
     * @return the compressed data, or {@code null} if no compressed data was found.
     */
    public CompressedAttributeData getCompressedData() {
        if (compressedData.get() == null) {
            try {
                AttributeData attributeData = getFileSystem().getAttributes().getAttribute(
                    file.getFileId(), DecmpfsDiskHeader.DECMPFS_ATTRIBUTE_NAME);

                if (attributeData != null) {
                    // The first one is kept if two threads get here at once, so that every caller closes the same one
                    compressedData.compareAndSet(null,
                        new CompressedAttributeData(getFileSystem(), this, attributeData));
                }
            } catch (IOException e) {
                throw new IllegalStateException("Error getting compressed data attribute", e);
            }
        }

        return compressedData.get();
    }

    /**
     * Gets the hard link file associated with this HFS+ file: the inode file {@code iNode<n>} that holds the data of a
     * hard link, where {@code n} is the link's reference number ({@code permissions.special}).
     *
     * <p>The inode is looked up by name in the private data directory's listing, then by its key in the private data
     * directory, then by its CNID; a lookup takes only a file record, and never one with the link's own CNID. How, and
     * the known limits shared with directory hard links, are in {@link MissingHardLinkTargetException}.</p>
     *
     * <ul>
     * <li>A file in the private data directory, by its catalog key, is not a link.</li>
     * <li>A file with the hard-link-chain flag, not typed as a hard link file, named exactly {@code iNode} followed by
     * its own CNID, is an inode, wherever it is (for example in a renamed private data directory): it is not looked
     * up, logs nothing, and is not a link (since 2.0.4).</li>
     * <li>A file typed as a hard link file ({@code hlnk}, creator {@code hfs+}) with the hard-link-chain flag (macOS
     * 10.5 and later) is looked up with all three lookups.</li>
     * <li>A file typed as a hard link file without the flag is a link written before macOS 10.5: its reference number
     * need not be a CNID, so its inode is looked up in the private data directory only, by its listing and by key,
     * never by CNID.</li>
     * <li>If no inode is found for a file typed as a hard link file, flagged or not: when it has no content of its
     * own (an empty data fork and no compressed content, as a link has), this method throws
     * {@link MissingHardLinkTargetException}; when it has content of its own (a non-empty data fork, or compressed
     * content in a decmpfs attribute), it is not taken as a link: a warning is logged (once per instance),
     * {@link #isHardLinkTargetUnresolved()} is {@code true}, this method returns {@code null} and the file reads its
     * own content, as in version 2.0.3. An empty ordinary file that happens to be typed {@code hlnk}/{@code hfs+}
     * cannot be told from a link whose inode is missing, so it throws.</li>
     * <li>A file with the flag but another type (a link whose Finder info is damaged) is looked up, as in version
     * 2.0.3, only in the private data directory, by its listing and by key, not by CNID. If no inode is found (none is
     * there, a lookup fails, or there is no private data directory), a warning is logged, the file is not a link,
     * {@link #isHardLinkTargetUnresolved()} is {@code true} and this method returns {@code null}.</li>
     * </ul>
     *
     * <p>Known limits, besides those in {@link MissingHardLinkTargetException}:</p>
     * <ul>
     * <li>no pre-10.5 volume has been tested: such links are tested by clearing the flag of a 10.5 link;</li>
     * <li>only the data fork is read from the inode: the resource fork stream ({@link #getStreams()}) is read from
     * the link's own record, so a link whose inode has a resource fork shows none (unchanged from version 2.0.3);</li>
     * <li>the outcome of a file whose inode is not found and that reads its own data (a flagged file of another
     * type, or a typed file with content of its own) is cached in this instance only: this instance does not look
     * again, a new instance does, and logs its warning again (so does, under concurrent first calls, one instance
     * possibly more than once). Nothing is remembered for the volume when a lookup of such a file failed with an
     * exception.</li>
     * </ul>
     *
     * <p>Changed in 2.0.4: an ordinary file (neither typed {@code hlnk}/{@code hfs+} nor flagged) returns
     * {@code null}, where version 2.0.3 threw "File is not hard linked" (or returned {@code null} on a volume without
     * a private data directory); a link written before macOS 10.5 is resolved, where 2.0.3 threw "File is not hard
     * linked".</p>
     *
     * @return the hardlink file, or {@code null} if this file is not a link: it is in the private data directory, it
     *     was returned by this method for a link, it is flagged, untyped and named {@code iNode} followed by its own
     *     CNID, it is neither typed {@code hlnk}/{@code hfs+} nor flagged, or no inode is found for it and it reads
     *     its own data as described above.
     * @throws IllegalStateException with the interruption as its cause, if the lookup is interrupted (the thread's
     *     interrupt flag is then set).
     * @throws MissingHardLinkTargetException if the file is typed {@code hlnk}/{@code hfs+}, has no content of its
     *     own, and no lookup finds its inode, including when the catalog cannot be read or is damaged on the way, or
     *     the root directory cannot be read to find the private data directory (then it has a cause). It is an
     *     {@link IllegalStateException}, not an {@link IOException}.
     */
    public HfsPlusFile getHardLinkFile() {
        HfsPlusFile cached = hardLinkFile;
        if (cached != null) {
            return cached;
        }
        if (hardLinkTarget || targetUnresolved) {
            // An inode found for a link reads its own data, and so does a file whose inode was not found.
            return null;
        }
        if (isNamedAsItsOwnInode()) {
            // The inode itself, reached outside the known private data directory: not a link.
            return null;
        }

        HardLinkTargetLookup lookup = new HardLinkTargetLookup(getFileSystem(), HardLinkTargets.Kind.INODE);
        HfsPlusDirectory privateDataDirectory = lookup.privateDirectory();
        if (privateDataDirectory != null && entry.isIn(privateDataDirectory)) {
            // This file is already under the private data directory, so it should be the root file.
            // Return null to fall through to the default reading logic.
            return null;
        }

        CatalogNodeId hardLinkRoot = new CatalogNodeId(file.getPermissions().getSpecial());
        long cnid = file.getFileId().getId();
        HfsPlusEntry inodeEntry;

        if (hasHardLinkFileType()) {
            inodeEntry = findTypedLinkTarget(lookup, hardLinkRoot, cnid);
        } else if (hasHardLinkFlag()) {
            // Not typed as a link: a link whose Finder info is damaged. Version 2.0.3 looked such a file up by name in
            // the private data directory. Not by CNID: that would read data version 2.0.3 did not.
            boolean lookedUp = privateDataDirectory != null || lookup.privateDirectoryFailed();
            inodeEntry = lookedUp ? lookup.findInPrivateDirectory(hardLinkRoot, entry.getName(), cnid) : null;
            if (inodeEntry == null) {
                String outcome = !lookedUp ? " was not found (no private data directory)"
                    : lookup.lookupFailed() ? " could not be looked up (a lookup failed)" : " was not found";
                log.warn("File with CNID " + cnid + " has the hard link flag, but " +
                    HardLinkTargets.Kind.INODE.nameFor(hardLinkRoot) + outcome + "; reading its own data");
                log.debug("File with CNID " + cnid + " is named " +
                    HardLinkLookupFailures.escape(entry.getName()));
                targetUnresolved = true;
            }
        } else {
            inodeEntry = null;
        }

        if (inodeEntry == null) {
            return null;
        }
        HfsPlusFile inode = new HfsPlusFile(inodeEntry, true);
        hardLinkFile = inode;
        return inode;
    }

    /**
     * Checks whether the file is an inode by its name: flagged, not typed as a hard link file, and named exactly
     * {@code iNode} followed by its own CNID. An inode has the hard-link-chain flag too; reached outside the known
     * private data directory (it was renamed, or its folder record carries another CNID), it would otherwise be taken
     * for a link whose Finder info is damaged.
     *
     * @return {@code true} if the file is named as its own inode.
     */
    private boolean isNamedAsItsOwnInode() {
        return hasHardLinkFlag() && !hasHardLinkFileType() &&
            HardLinkTargets.Kind.INODE.nameFor(file.getFileId()).equals(entry.getName());
    }

    /**
     * Looks up the inode of a file typed as a hard link file: with all three lookups if it has the hard-link-chain
     * flag, without the lookup by CNID if not (a link written before macOS 10.5).
     *
     * @return the inode's entry, or {@code null} if none is found and the file has content of its own: it is then
     *     unresolved, and reads its own data.
     * @throws MissingHardLinkTargetException if none is found and the file has no content of its own (if its
     *     compressed data attribute cannot be read, with a checked or an unchecked failure, that failure is suppressed
     *     in it).
     * @throws IllegalStateException if reading the compressed data attribute is interrupted (the thread's interrupt
     *     flag is then set).
     */
    private HfsPlusEntry findTypedLinkTarget(HardLinkTargetLookup lookup, CatalogNodeId hardLinkRoot, long cnid) {
        try {
            return hasHardLinkFlag()
                ? lookup.find(hardLinkRoot, entry.getName(), cnid)
                // A link written before macOS 10.5: its reference number need not be a CNID.
                : lookup.findWithoutCnid(hardLinkRoot, entry.getName(), cnid);
        } catch (MissingHardLinkTargetException e) {
            boolean ownContent;
            try {
                ownContent = hasOwnContent();
            } catch (RuntimeException compressionFailure) {
                // An unreadable decmpfs attribute (an IllegalStateException), or a damaged attributes B-tree whose
                // reader fails unchecked: whether the file has content of its own is unknown, so it is a link.
                HardLinkLookupFailures.stopIfInterrupted("the compressed data of the file with CNID " + cnid,
                    compressionFailure);
                e.addSuppressed(compressionFailure);
                throw e;
            }
            if (!ownContent) {
                throw e;
            }
            // A link has no content of its own: a file with some is not taken as a link, as version 2.0.3 read it.
            log.warn("File with CNID " + cnid + " is typed as a hard link, but " + e.getTargetName() +
                " was not found and it has content of its own; reading its own data");
            log.debug("File with CNID " + cnid + " is named " + HardLinkLookupFailures.escape(entry.getName()) + ": " +
                e.getMessage());
            targetUnresolved = true;
            return null;
        }
    }

    /**
     * Checks whether no hard link inode was found for this file, which therefore reads its own data instead (see
     * {@link #getHardLinkFile()}): a file with the hard-link-chain flag that is not typed as a hard link file
     * ({@code hlnk}/{@code hfs+}), a hard link whose Finder info is damaged; or a file typed as a hard link file that
     * has content of its own (a non-empty data fork, or compressed content).
     *
     * <p>For such a file this method calls {@link #getHardLinkFile()}, which looks the inode up only if this instance
     * has not done so already; for any other file it does no lookup.</p>
     *
     * @return {@code true} if the inode was not found and the file reads its own data: for a flagged, untyped file,
     *     none is there, a lookup failed, or the volume has no private data directory (then no lookup is made); for a
     *     typed file with content of its own, no lookup found it. {@code false} for an ordinary file, a link whose
     *     inode is found, an inode (one returned by {@link #getHardLinkFile()}, one in the private data directory, or
     *     a flagged, untyped file named {@code iNode} followed by its own CNID, wherever it is), and a typed file with
     *     no content of its own (whose missing inode throws {@link MissingHardLinkTargetException} from the other
     *     methods instead; this method does no lookup for it).
     * @throws IllegalStateException if the lookup is interrupted (see {@link #getHardLinkFile()}), or a typed file
     *     with an empty data fork is flagged compressed and its compressed data attribute cannot be read.
     */
    public boolean isHardLinkTargetUnresolved() {
        boolean typed = hasHardLinkFileType();
        if (typed ? !hasOwnContent() : !hasHardLinkFlag()) {
            // An ordinary file; or a typed link with no content of its own, which throws rather than read nothing.
            return false;
        }
        getHardLinkFile();
        return targetUnresolved;
    }

    /**
     * Checks whether the file has content of its own, which a hard link does not: a non-empty data fork, or
     * compressed content (decmpfs; its data fork is then empty).
     *
     * @return {@code true} if the data fork is not empty or the file is compressed (see {@link #isCompressed()}).
     * @throws IllegalStateException if the file is flagged compressed and its compressed data attribute cannot be
     *     read.
     */
    private boolean hasOwnContent() {
        return file.getDatas().getTotalSize() != 0 || isCompressed();
    }

    /**
     * Checks whether the file has the Finder type and creator of a file hard link.
     *
     * @return {@code true} if the type is {@code hlnk} and the creator {@code hfs+}.
     */
    private boolean hasHardLinkFileType() {
        return file.getUserInfo().getFileType() == CatalogFile.HARDLINK_FILE_TYPE &&
            file.getUserInfo().getFileCreator() == CatalogFile.HARDLINK_FILE_CREATOR;
    }

    @Override
    public boolean isValid() {
        return entry.isValid();
    }

    @Override
    public HfsPlusFileSystem getFileSystem() {
        return (HfsPlusFileSystem) entry.getFileSystem();
    }

    /**
     * Gets the slack space after the file's data: for a hard link, after its inode's data.
     *
     * @return the slack space, empty for a compressed file.
     * @throws IOException if the data cannot be read.
     * @throws MissingHardLinkTargetException if the file is a hard link whose inode cannot be found (see
     *     {@link #getHardLinkFile()}); an {@link IllegalStateException}, not an {@link IOException}.
     */
    @Override
    public byte[] getSlackSpace() throws IOException {
        // A hard link's data is its inode's, and the link's own record is never flagged compressed: test the inode.
        HfsPlusFile dataFile = isHardLinked() ? getHardLinkFile() : this;
        if (dataFile.isCompressed()) {
            return new byte[0];
        }

        int blockSize = getFileSystem().getVolumeHeader().getBlockSize();

        int slackSpaceSize = blockSize - (int) (getLength() % blockSize);

        if (slackSpaceSize == blockSize) {
            slackSpaceSize = 0;
        }

        byte[] slackSpace = new byte[slackSpaceSize];
        read(getLength(), ByteBuffer.wrap(slackSpace));

        return slackSpace;
    }

    @Override
    public Map<String, FSFile> getStreams() {
        Map<String, FSFile> streams = new HashMap<String, FSFile>();

        if (file.getResources().getTotalSize() > 0) {
            streams.put("rsrc", new ResourceForkFile());
        }

        return streams;
    }

    /**
     * Gets the catalog file.
     *
     * @return the catalog file.
     */
    public CatalogFile getCatalogFile() {
        return file;
    }

    @Override
    public final String toString() {
        return String.format("HfsPlusFile:[%s '%s']", getCatalogFile().getFileId(), entry.getName());
    }

    /**
     * A file for the resource fork stream.
     */
    public class ResourceForkFile implements FSFile {
        /**
         * Gets the catalog file for the resource fork file.
         *
         * @return the catalog file.
         */
        public CatalogFile getCatalogFile() {
            return file;
        }

        @Override
        public long getLength() {
            return file.getResources().getTotalSize();
        }

        @Override
        public void setLength(long length) throws IOException {
            throw new UnsupportedOperationException("Not implemented yet");
        }

        @Override
        public void read(long fileOffset, ByteBuffer dest) throws IOException {
            HfsPlusFileSystem fs = (HfsPlusFileSystem) getFileSystem();
            file.getResources().read(fs, fileOffset, dest);
        }

        @Override
        public void write(long fileOffset, ByteBuffer src) throws IOException {
            throw new UnsupportedOperationException("Not implemented yet");
        }

        @Override
        public void flush() throws IOException {
        }

        @Override
        public boolean isValid() {
            return entry.isValid();
        }

        @Override
        public FileSystem<?> getFileSystem() {
            return HfsPlusFile.this.getFileSystem();
        }
    }
}
