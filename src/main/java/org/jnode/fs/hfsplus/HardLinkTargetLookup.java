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
import org.jnode.fs.hfsplus.HardLinkLookupMemory.Scope;
import org.jnode.fs.hfsplus.MissingReasons.Reason;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds the target of a hard link, trying three lookups in turn until one finds a record of the right kind:
 *
 * <ol>
 * <li>by name in the listing of the private directory;</li>
 * <li>by key in the private directory ({@link HardLinkTargets#findInDirectory});</li>
 * <li>by CNID ({@link HardLinkTargets#findByCnid}), not for a link written before macOS 10.5.</li>
 * </ol>
 *
 * <p>The private directory is looked for when the lookup is made; a failure to find it, with a checked or an
 * unchecked exception, is recorded like a failed lookup (a failed lookup by key of the private directory was logged
 * once for the volume already, so it is logged at debug level here). A listing of the private directory that failed
 * to load is a failed lookup too: it is logged once and not read again on that volume (see
 * {@link HardLinkLookupMemory}), unless the load was interrupted. A record with the link's own CNID is never taken as
 * its target. A lookup that fails with an exception, checked or not, does not stop the next one; if a later lookup
 * finds the target, the earlier failures are logged: at warning level once per volume and kind of target, at debug
 * level after that. If none finds the target, a {@link MissingHardLinkTargetException} says why each lookup did not
 * find it. An interruption stops the lookups at once with an {@link IllegalStateException} (see
 * {@link HardLinkLookupFailures}).</p>
 *
 * <p>A target that no lookup found, with no lookup failing, is remembered for the volume (see
 * {@link HardLinkLookupMemory}): a later {@link #find} for the same target throws at once.</p>
 *
 * <p>Cost per call: the listing is read once per volume (the private directory's entry is shared). The lookup by key
 * is one descent of the catalog B-tree. The lookup by CNID is one descent (the thread record) when the thread record
 * names the private directory's CNID as the parent and the lookup by key did not fail, since the record it names is
 * the one the lookup by key read;
 * otherwise two (the thread record and the record), and one more (the parent's thread record) when the private
 * directory is known and the thread record names another parent. A descent reads one node per tree level. So once the
 * private directory is known, a link costs at most four descents, by the depth of the catalog B-tree, and two for a
 * target in the private directory: it does not grow with the number of links or files on the volume. While the
 * private directory is not known (the root directory's listing failed to load and the lookup by key failed or found
 * nothing, which is not remembered), each lookup, and each call of
 * {@link HfsPlusFileSystem#getPrivateDataDirectory()} or {@link HfsPlusFileSystem#getPrivateDirectoryDataDirectory()},
 * also lists the root directory again, with an error logged by {@link HfsPlusDirectory} each time, as version 2.0.3
 * did. The cost is paid per {@link HfsPlusFile} or
 * {@link HfsPlusDirectory} instance (each caches what it found), unless the target is remembered as missing; callers
 * make several instances per item (the engine makes two {@link HfsPlusFile} per file, and a new
 * {@link HfsPlusDirectory} per {@code getDirectory()} call). A failed lookup is not remembered, so a lookup that keeps
 * failing costs the descents on every call of a typed link (and, when the private directory's listing failed to load,
 * the key and CNID lookups still run each time).</p>
 *
 * <p>The public description of these lookups, and their known limits, are in
 * {@link MissingHardLinkTargetException}.</p>
 *
 * <p>The package-private {@link #findInDirectory} and {@link #findByCnid(CatalogNodeId, HardLinkTargets.KeyLookup)}
 * wrappers exist so that tests can run one lookup alone, to isolate one condition (see {@code AGENTS.md}).</p>
 */
class HardLinkTargetLookup {

    private static final Logger log = LoggerFactory.getLogger(HardLinkTargetLookup.class);

    private final HfsPlusFileSystem fs;
    private final HardLinkTargets.Kind kind;
    private final HfsPlusDirectory privateDirectory;
    /** The failure to find the private directory, or {@code null}: recorded as a failed lookup of each target. */
    private final IOException privateDirectoryFailure;
    /**
     * Whether {@link #privateDirectoryFailure} was logged already, once for the volume, by
     * {@link HfsPlusFileSystem#findPrivateDirectory} (a {@link HfsPlusFileSystem.PrivateDirectoryUnknownException}).
     */
    private final boolean privateDirectoryFailureLogged;
    /** Whether a lookup of the last {@link #findInPrivateDirectory} call failed with an exception. */
    private boolean lookupFailed;

    /**
     * Makes a lookup, and looks for the private directory of the kind.
     *
     * @throws IllegalStateException if looking for the private directory is interrupted.
     */
    HardLinkTargetLookup(HfsPlusFileSystem fs, HardLinkTargets.Kind kind) {
        this.fs = fs;
        this.kind = kind;
        HfsPlusDirectory directory = null;
        IOException failure = null;
        try {
            directory = fs.findPrivateDirectory(kind);
        } catch (IOException | RuntimeException e) {
            // A damaged root folder can fail with an unchecked exception too (no root entry, a truncated record).
            HardLinkLookupFailures.stopIfInterrupted("the " + kind.directoryName(), e);
            failure = new IOException("Error finding the " + kind.directoryName() + ": " +
                (e instanceof IOException ? e.getMessage() : e.toString()), e);
        }
        this.privateDirectory = directory;
        this.privateDirectoryFailure = failure;
        this.privateDirectoryFailureLogged = failure != null &&
            failure.getCause() instanceof HfsPlusFileSystem.PrivateDirectoryUnknownException;
    }

    /**
     * @return the private directory of the kind, or {@code null} if there is none or looking for it failed.
     */
    HfsPlusDirectory privateDirectory() {
        return privateDirectory;
    }

    /**
     * @return whether looking for the private directory failed with an exception.
     */
    boolean privateDirectoryFailed() {
        return privateDirectoryFailure != null;
    }

    /**
     * Finds the target of a hard link with the hard-link-chain flag (macOS 10.5 and later), with all three lookups.
     *
     * @param linkReference the link's reference number ({@code permissions.special}).
     * @param linkName the link's name, for messages.
     * @param linkCnid the link's CNID: a record with this CNID is not taken as the target.
     * @return the target's entry: the one listed in the private directory, or one made from the record found by key
     *     (its parent is the private directory) or by CNID (it has no parent).
     * @throws MissingHardLinkTargetException if no lookup finds the target.
     * @throws IllegalStateException if a lookup is interrupted; the thread's interrupt flag is set.
     */
    HfsPlusEntry find(CatalogNodeId linkReference, String linkName, long linkCnid) {
        return find(linkReference, linkName, linkCnid, Scope.WITH_CNID);
    }

    /**
     * Finds the target of a file hard link written before macOS 10.5 (typed as a link, without the hard-link-chain
     * flag), by name in the listing of the private directory and by key in it only: its reference number need not be
     * a CNID, so it is not looked up by CNID.
     *
     * @param linkReference the link's reference number ({@code permissions.special}).
     * @param linkName the link's name, for messages.
     * @param linkCnid the link's CNID: a record with this CNID is not taken as the target.
     * @return the target's entry, listed in the private directory or made from the record found by key.
     * @throws MissingHardLinkTargetException if neither lookup finds the target, or there is no private directory.
     * @throws IllegalStateException if a lookup is interrupted; the thread's interrupt flag is set.
     */
    HfsPlusEntry findWithoutCnid(CatalogNodeId linkReference, String linkName, long linkCnid) {
        return find(linkReference, linkName, linkCnid, Scope.PRIVATE_DIRECTORY_ONLY);
    }

    /**
     * Finds a target with the lookups of the scope, unless it is remembered as missing for the volume.
     *
     * @param linkReference the link's reference number ({@code permissions.special}).
     * @param linkName the link's name, for messages.
     * @param linkCnid the link's CNID: a record with this CNID is not taken as the target.
     * @param scope which lookups to make: with or without the lookup by CNID.
     * @return the target's entry.
     * @throws MissingHardLinkTargetException if no lookup finds the target.
     * @throws IllegalStateException if a lookup is interrupted; the thread's interrupt flag is set.
     */
    private HfsPlusEntry find(CatalogNodeId linkReference, String linkName, long linkCnid, Scope scope) {
        HardLinkLookupMemory memory = fs.hardLinkLookups();
        MissingReasons known = memory.knownMissingTarget(kind, linkReference, scope, linkCnid);
        if (known != null) {
            throw new HardLinkLookupFailures(kind, linkReference).missing(linkName, linkCnid, known);
        }

        MissingReasons reasons = new MissingReasons();
        HardLinkLookupFailures failures = new HardLinkLookupFailures(kind, linkReference);
        HfsPlusEntry found = findUnderPrivateDirectory(linkReference, linkCnid, reasons, failures);
        if (found == null && scope == Scope.WITH_CNID) {
            found = findByCnid(linkReference, linkCnid, reasons, failures);
        } else if (found == null) {
            reasons.add(Reason.NOT_LOOKED_UP_BY_CNID);
        }
        if (found != null) {
            failures.logFound(linkName, linkCnid, memory);
            return found;
        }

        if (failures.isEmpty()) {
            memory.rememberMissingTarget(kind, linkReference, scope, linkCnid, reasons);
        }
        throw failures.missing(linkName, linkCnid, reasons);
    }

    /**
     * Finds the target of a hard link with the first two lookups only, by name in the listing of the private directory
     * and by key in it, as version 2.0.3 found a target by name there; the lookup by CNID is not tried, and nothing is
     * remembered for the volume. Failed lookups are logged (when the target is found after one, at warning level once
     * per volume and kind, as for {@link #find}; when it is not found, at warning level); {@link #lookupFailed()} then
     * returns {@code true}.
     *
     * @param linkReference the link's reference number ({@code permissions.special}).
     * @param linkName the link's name, for messages.
     * @param linkCnid the link's CNID: a record with this CNID is not taken as the target.
     * @return the target's entry, or {@code null} if no lookup found it or a lookup failed.
     * @throws IllegalStateException if a lookup is interrupted; the thread's interrupt flag is set.
     */
    HfsPlusEntry findInPrivateDirectory(CatalogNodeId linkReference, String linkName, long linkCnid) {
        HardLinkLookupFailures failures = new HardLinkLookupFailures(kind, linkReference);
        HfsPlusEntry found = findUnderPrivateDirectory(linkReference, linkCnid, new MissingReasons(), failures);
        if (found != null) {
            failures.logFound(linkName, linkCnid, fs.hardLinkLookups());
        } else {
            failures.log(linkName, linkCnid);
        }
        lookupFailed = !failures.isEmpty();
        return found;
    }

    /**
     * @return whether a lookup of the last {@link #findInPrivateDirectory} call, or looking for the private directory,
     *     failed with an exception.
     */
    boolean lookupFailed() {
        return lookupFailed;
    }

    /**
     * The lookups by name in the listing of the private directory, then by key in it.
     *
     * @return the target's entry, or {@code null}; why each lookup did not find it is added to {@code reasons} or
     *     {@code failures}.
     */
    private HfsPlusEntry findUnderPrivateDirectory(CatalogNodeId linkReference, long linkCnid, MissingReasons reasons,
                                                   HardLinkLookupFailures failures) {
        if (privateDirectory == null) {
            if (privateDirectoryFailureLogged) {
                // Logged once for the volume when it was looked for: kept in the exception, at debug level here.
                failures.addLogged(privateDirectoryFailure);
            } else if (privateDirectoryFailure != null) {
                failures.add("finding the " + kind.directoryName(), privateDirectoryFailure);
            } else {
                reasons.add(Reason.NO_PRIVATE_DIRECTORY);
            }
            return null;
        }

        HfsPlusEntry listed = findListed(linkReference, linkCnid, reasons, failures);
        if (listed != null) {
            return listed;
        }

        String name = kind.nameFor(linkReference);
        try {
            LeafRecord record = findInDirectory(privateDirectory, linkReference);
            if (record != null && kind.cnidOf(record) != linkCnid) {
                return new HfsPlusEntry(fs, privateDirectory, name, record);
            }
            if (record == null) {
                reasons.add(Reason.NOT_KEYED);
            } else {
                reasons.addForTheLinkItself(Reason.NOT_KEYED);
            }
        } catch (IOException | RuntimeException e) {
            failures.add("looking up " + name + " by key", e);
        }
        failures.stopIfInterrupted(null);
        return null;
    }

    /**
     * The lookup by name in the listing of the private directory. A listing that failed to load is a failure: it is
     * logged once, when it is remembered for the volume, and is not read again on this volume; later lookups keep it
     * in their exception, and log it at debug level only.
     *
     * <p>{@link HfsPlusDirectory} reads a listing that failed to load as empty, so an interruption during the load
     * shows only in the thread's interrupt flag, which is checked before the failure is remembered: an interrupted
     * load is not remembered. An {@link java.io.InterruptedIOException} that leaves the flag clear (a timed-out read)
     * cannot be told apart from a damaged listing there, and is remembered as a failed load.</p>
     */
    private HfsPlusEntry findListed(CatalogNodeId linkReference, long linkCnid, MissingReasons reasons,
                                    HardLinkLookupFailures failures) {
        String listing = "listing the " + kind.directoryName();
        if (fs.hardLinkLookups().isPrivateListingFailed(kind)) {
            failures.addLogged(new IOException(notLoaded() + " (an earlier load failed; not read again)"));
            return null;
        }

        try {
            HfsPlusEntry listed = (HfsPlusEntry) privateDirectory.getEntry(kind.nameFor(linkReference));
            if (listed != null && kind.matches(listed.record) && kind.cnidOf(listed.record) != linkCnid) {
                return listed;
            }
            if (listed == null && !privateDirectory.isListed()) {
                // HfsPlusDirectory logged the failed load and listed nothing: that is not "not found". An interrupted
                // load is not a damaged listing, so it is not remembered.
                failures.stopIfInterrupted(null);
                IOException failure = new IOException(notLoaded());
                if (fs.hardLinkLookups().rememberPrivateListingFailed(kind)) {
                    log.warn(notLoaded() + "; it is not read again on this volume, and hard link targets are looked " +
                        "up by key and by CNID only");
                }
                failures.addLogged(failure);
            } else if (listed == null) {
                reasons.add(Reason.NOT_LISTED);
            } else if (kind.matches(listed.record)) {
                reasons.addForTheLinkItself(Reason.LISTED_NOT_TARGET);
            } else {
                reasons.add(Reason.LISTED_NOT_TARGET);
            }
        } catch (IOException | RuntimeException e) {
            // HfsPlusDirectory logs a failed load and lists nothing, but a damaged key in the listing can still fail.
            failures.add(listing, new IOException("Error " + listing + ": " + e, e));
        }
        failures.stopIfInterrupted(null);
        return null;
    }

    /**
     * @return the reason for a lookup in a private directory whose listing could not be loaded.
     */
    private String notLoaded() {
        return "the listing of the " + kind.directoryName() + " could not be loaded";
    }

    /**
     * The lookup by CNID.
     *
     * @return the target's entry, without a parent, or {@code null}.
     */
    private HfsPlusEntry findByCnid(CatalogNodeId linkReference, long linkCnid, MissingReasons reasons,
                                    HardLinkLookupFailures failures) {
        String name = kind.nameFor(linkReference);
        try {
            HardLinkTargets.KeyLookup keyLookup = reasons.has(Reason.NOT_KEYED)
                ? HardLinkTargets.KeyLookup.ANSWERED
                : HardLinkTargets.KeyLookup.NOT_ANSWERED;
            LeafRecord record = findByCnid(linkReference, keyLookup);
            if (record != null && linkCnid != linkReference.getId()) {
                return new HfsPlusEntry(fs, null, name, record);
            }
            if (record != null) {
                reasons.addForTheLinkItself(Reason.CNID_IS_LINK);
            } else {
                reasons.add(privateDirectory == null ? Reason.NO_CNID_RECORD : Reason.NO_CNID_RECORD_IN_DIRECTORY);
            }
        } catch (IOException | RuntimeException e) {
            failures.add("looking up " + name + " by CNID", e);
        }
        failures.stopIfInterrupted(null);
        return null;
    }

    /**
     * The lookup by key; see {@link HardLinkTargets#findInDirectory}.
     */
    LeafRecord findInDirectory(HfsPlusDirectory directory, CatalogNodeId linkReference) throws IOException {
        return HardLinkTargets.findInDirectory(fs, kind, linkReference, directory);
    }

    /**
     * The lookup by CNID; see {@link HardLinkTargets#findByCnid}. The thread record's parent must be the private
     * directory when it is known.
     *
     * @param keyLookup whether the lookup by key ran without failing.
     */
    LeafRecord findByCnid(CatalogNodeId linkReference, HardLinkTargets.KeyLookup keyLookup) throws IOException {
        return HardLinkTargets.findByCnid(fs, kind, linkReference, privateDirectory, keyLookup);
    }
}
