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

/**
 * Thrown when the target of an HFS+ hard link cannot be found: the inode file {@code iNode<n>} of a file hard link,
 * or the folder {@code dir_<n>} of a directory hard link. The link's data or contents are in the target, so they
 * cannot be read.
 *
 * <p>The cause, if any, is the first {@link java.io.IOException} met while looking the target up (the catalog or the
 * root directory could not be read, or is damaged, or the private directory's listing could not be loaded; an
 * unchecked exception from a lookup is wrapped in one); a failure of a later lookup is added as a suppressed
 * exception. Without a cause, every lookup that could run found nothing, and that outcome is remembered for the
 * volume, for up to about 100,000 targets (beyond that, each call looks again): a later lookup of the same target
 * throws a new exception with the same reasons at once. An interrupted lookup throws a plain
 * {@link IllegalStateException} instead. The message names the link; control characters in its name are escaped as a
 * backslash, {@code u} and four hexadecimal digits.</p>
 *
 * <p>How a target is looked up ({@link HfsPlusFile#getHardLinkFile()}, {@link HfsPlusDirectory#getHardLinkFolder()}):
 * by name in the listing of the private directory ({@code \0\0\0\0HFS+ Private Data} for inodes,
 * {@code .HFS+ Private Directory Data\r} for folders), then by its key in that directory, then by its CNID. Each
 * lookup takes only a record of the target's kind (a file record for an inode, a folder record for a folder), and
 * never one with the link's own CNID. A lookup that fails with an exception does not stop the next one.</p>
 *
 * <p>The lookups by name in the listing and by key take a record named {@code iNode<n>} or {@code dir_<n>} in the
 * private directory whatever its CNID: links written before macOS 10.5 need that (their {@code n} need not be a
 * CNID), as version 2.0.3 did. Only the lookup by CNID checks that the record's CNID is {@code n}, and where its
 * parent is (see below). The lookup by CNID's last step reads the record by the parent and name its thread record
 * gives, so it has the same case-folding limit as the lookup by key.</p>
 *
 * <p>Known limits, shared by file and directory hard links:</p>
 * <ul>
 * <li>the lookup by CNID needs the link reference number to be the target's CNID, as on volumes written by macOS
 * 10.5 and later;</li>
 * <li>when the private directory exists, the lookup by CNID takes only a target whose thread record puts it in a
 * folder whose own thread record puts it in the root folder under the private directory's name (the private
 * directory, when its folder record carries a damaged CNID; one more descent of the catalog B-tree): a target moved
 * out of it into a user folder is not recovered, and the link fails with this exception. A thread record that names
 * the private directory's own CNID adds nothing to a lookup by key that did not fail, which read that record
 * already;</li>
 * <li>a target found by CNID has no parent entry, whether or not the private directory is found; a target found by
 * name in the listing or by key is not checked further to be in the private directory;</li>
 * <li>a target whose name is not exactly {@code iNode<n>} or {@code dir_<n>} is not found, and the lookup by key
 * compares names as Java strings, without the case folding of HFS+ (see
 * {@link org.jnode.fs.hfsplus.catalog.Catalog#getRecord(org.jnode.fs.hfsplus.catalog.CatalogNodeId,
 * HfsUnicodeString)}): on an HFS+ volume it can miss a name that the listing would find;</li>
 * <li>the private directory is looked for by name in the root directory's listing, then by its key in the root
 * folder (also when the listing fails). The lookup by key finds {@code \0\0\0\0HFS+ Private Data} also when the
 * root folder's records span several leaf nodes (HFS+ sorts NUL after every other character; a second descent looks
 * for it there), but can miss {@code .HFS+ Private Directory Data\r} there (it compares in Java order, not with the
 * case folding of HFS+; see {@link HfsPlusFileSystem#getPrivateDirectoryDataDirectory()}). The directory found is
 * remembered for the volume, and so is its absence once the root directory has been listed; a failure to find it is
 * not (a failed lookup by key is logged once per volume);</li>
 * <li>the target found is cached in the {@link HfsPlusFile} or {@link HfsPlusDirectory} instance only; callers that
 * make several instances for one item (a new {@link HfsPlusDirectory} per {@code getDirectory()} call) repeat the
 * lookup per instance. A target that no lookup found, with no lookup failing, is remembered for the volume (up to
 * about 100,000 targets, about 66 bytes each; the volume is assumed not to change), so later calls on any instance
 * throw at once. A failure with an exception is not remembered: each call repeats the lookups. Once the private
 * directory is known, that is up to four descents of the catalog B-tree (one node read per tree level each): one by
 * key, and by CNID one for the thread record, one for the record, and one for the parent's thread record only when
 * the thread record names a parent other than the private directory's CNID (when it names that CNID and the lookup by
 * key did not fail, the lookup by CNID stops after its first descent). The cost does not grow with the number of
 * links or files on the volume. While the private directory is not known (the root directory's listing failed to
 * load and the lookup by key failed or found nothing, so that nothing is remembered), each lookup, and each call of
 * {@link HfsPlusFileSystem#getPrivateDataDirectory()} or {@link HfsPlusFileSystem#getPrivateDirectoryDataDirectory()},
 * lists the root directory again, with an error logged each time, as version 2.0.3 did;</li>
 * <li>a private directory whose listing failed to load is logged once and not listed again on that volume; it counts
 * as a failed lookup on every later call (kept in this exception, logged at debug level). An interrupted load is not
 * remembered, unless the interruption left the thread's interrupt flag clear (for example a timed-out read), which
 * cannot be told apart from a damaged listing;</li>
 * <li>a walk of the tree that follows directory hard links can loop on a crafted volume, with or without a private
 * directory data directory: a folder {@code dir_<n>} can contain a link to {@code n}, and with no private directory
 * data directory a folder found by CNID is not checked to be anywhere in particular (it can be an ancestor of the
 * link). A caller that walks the tree should keep the CNIDs of the folders it has entered and not enter one
 * again;</li>
 * <li>a file hard link's resource fork ({@link HfsPlusFile#getStreams()}) is read from the link's own record, not
 * from its inode, so it reads as absent for a link whose inode holds it (unchanged from version 2.0.3).</li>
 * </ul>
 */
public class MissingHardLinkTargetException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    private final String targetName;
    private final long linkCnid;

    MissingHardLinkTargetException(String message, String targetName, long linkCnid, Throwable cause) {
        super(message, cause);
        this.targetName = targetName;
        this.linkCnid = linkCnid;
    }

    /**
     * @return the name of the missing target: {@code iNode<n>} or {@code dir_<n>}.
     */
    public String getTargetName() {
        return targetName;
    }

    /**
     * @return the CNID of the hard link whose target is missing.
     */
    public long getLinkCnid() {
        return linkCnid;
    }
}
