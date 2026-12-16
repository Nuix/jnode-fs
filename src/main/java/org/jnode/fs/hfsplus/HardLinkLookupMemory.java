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

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;

/**
 * What the hard link lookups of one volume remember, so that a broken link does not cost a full lookup again on every
 * {@link HfsPlusFile} or {@link HfsPlusDirectory} instance made for it: the targets that no lookup found with no
 * lookup failing, and the private directories whose listing failed to load. The volume is assumed not to change while
 * mounted (read-only use). Thread-safe. The private directory's {@link HfsPlusDirectory} instance is shared by every
 * lookup of the volume; its listing is published through a volatile field, so a thread sees either no listing (and
 * loads it again) or a whole one.
 *
 * <p>Cost: a missing target is remembered per target (its kind, reference number and the set of lookups made), or per
 * link when a lookup rejected the link itself. Each entry takes about 66 bytes of heap (a hash map node, a 24-byte
 * key and its share of the table; the reasons are a cached {@link Byte}): measured 6,489 KiB for 100,000 entries on
 * JDK 17 ({@code HardLinkLookupMemoryTest}). The count grows with the number of distinct broken hard link targets on
 * the volume, and stops at about {@link #MAX_MISSING_TARGETS} (about 6.5 MB): beyond that, a missing target is not
 * remembered and each call repeats its lookups. The cap is soft: the count is checked before the entry is added,
 * without a lock, so threads that remember targets at the same moment can each add one past it (at most one more per
 * concurrent thread). A failed private listing, a failed lookup by key of a private directory, and a target found
 * after a failed lookup (the last two for their warning only) are one entry per kind.</p>
 */
final class HardLinkLookupMemory {

    /**
     * About the most missing targets remembered per volume: a soft cap, which concurrent threads can pass by one entry
     * each (see the class description).
     */
    static final int MAX_MISSING_TARGETS = 100_000;

    /**
     * Which lookups were made for a link: a link written before macOS 10.5 is not looked up by CNID.
     */
    enum Scope {
        /** By listing, by key, and by CNID. */
        WITH_CNID,
        /** By listing and by key in the private directory only. */
        PRIVATE_DIRECTORY_ONLY
    }

    /** The targets that no lookup found, with no lookup failing, and the reasons, as {@link MissingReasons} bits. */
    private final ConcurrentMap<Key, Byte> missingTargets = new ConcurrentHashMap<>();
    /** The kinds whose private directory's listing failed to load (not interrupted): it is not listed again. */
    private final Set<HardLinkTargets.Kind> unlistedPrivateDirectories = ConcurrentHashMap.newKeySet();
    /** The kinds whose private directory's lookup by key in the root folder failed, logged at warning level once. */
    private final Set<HardLinkTargets.Kind> failedPrivateKeyLookups = ConcurrentHashMap.newKeySet();
    /** The kinds for which a target was found after a lookup failed, logged at warning level once. */
    private final Set<HardLinkTargets.Kind> foundAfterFailure = ConcurrentHashMap.newKeySet();

    /**
     * @param kind the kind of target.
     * @param linkReference the link's reference number.
     * @param scope the lookups that would be made.
     * @param linkCnid the link's CNID.
     * @return why the target was not found by an earlier lookup with no failure, for this target or this link; or
     *     {@code null}.
     */
    MissingReasons knownMissingTarget(HardLinkTargets.Kind kind, CatalogNodeId linkReference, Scope scope,
                                      long linkCnid) {
        Byte reasons = missingTargets.get(Key.forTarget(kind, linkReference, scope));
        if (reasons == null) {
            reasons = missingTargets.get(Key.forLink(kind, linkReference, scope, linkCnid));
        }
        return reasons == null ? null : MissingReasons.of(reasons);
    }

    /**
     * Remembers that no lookup found a target, and none failed: for the target, or for the link alone when a lookup
     * rejected the link itself. Nothing is remembered once {@link #MAX_MISSING_TARGETS} are (a soft cap: see the class
     * description).
     */
    void rememberMissingTarget(HardLinkTargets.Kind kind, CatalogNodeId linkReference, Scope scope, long linkCnid,
                               MissingReasons reasons) {
        if (missingTargets.size() >= MAX_MISSING_TARGETS) {
            return;
        }
        Key key = reasons.isAboutTheLink()
            ? Key.forLink(kind, linkReference, scope, linkCnid)
            : Key.forTarget(kind, linkReference, scope);
        missingTargets.putIfAbsent(key, reasons.bits());
    }

    /**
     * @return how many missing targets are remembered.
     */
    int missingTargetCount() {
        return missingTargets.size();
    }

    /**
     * @return whether the listing of the private directory of the kind failed to load earlier on this volume.
     */
    boolean isPrivateListingFailed(HardLinkTargets.Kind kind) {
        return unlistedPrivateDirectories.contains(kind);
    }

    /**
     * Remembers that the listing of the private directory of the kind failed to load: it is not read again.
     *
     * @return {@code true} if it was not remembered before, so that the caller logs it once per volume.
     */
    boolean rememberPrivateListingFailed(HardLinkTargets.Kind kind) {
        return unlistedPrivateDirectories.add(kind);
    }

    /**
     * Notes that looking up the private directory of the kind by its key in the root folder failed. The lookup is not
     * remembered: it is made again on the next call; only its warning is given once.
     *
     * @return {@code true} if it had not failed before on this volume, so that the caller logs it at warning level.
     */
    boolean rememberPrivateKeyLookupFailed(HardLinkTargets.Kind kind) {
        return failedPrivateKeyLookups.add(kind);
    }

    /**
     * Notes that a lookup of a target of the kind failed and a later lookup found it. Nothing else is remembered: the
     * next link looks its target up again; only the warning is given once.
     *
     * @return {@code true} if it had not happened before on this volume, so that the caller logs it at warning level.
     */
    boolean rememberFoundAfterFailure(HardLinkTargets.Kind kind) {
        return foundAfterFailure.add(kind);
    }

    /**
     * A missing target's key: its kind, reference number and lookups, and whether it holds for one link only, with
     * that link's CNID (any CNID, 0 included, is a link's own). 24 bytes with compressed object pointers.
     */
    private static final class Key {
        private final byte kindAndScope;
        private final boolean perLink;
        private final int linkReference;
        private final int linkCnid;

        private Key(HardLinkTargets.Kind kind, CatalogNodeId linkReference, Scope scope, boolean perLink,
                    long linkCnid) {
            this.kindAndScope = (byte) (kind.ordinal() * Scope.values().length + scope.ordinal());
            this.perLink = perLink;
            this.linkReference = (int) linkReference.getId();
            this.linkCnid = (int) linkCnid;
        }

        /**
         * @return the key for every link to the target.
         */
        static Key forTarget(HardLinkTargets.Kind kind, CatalogNodeId linkReference, Scope scope) {
            return new Key(kind, linkReference, scope, false, 0);
        }

        /**
         * @return the key for the one link with this CNID.
         */
        static Key forLink(HardLinkTargets.Kind kind, CatalogNodeId linkReference, Scope scope, long linkCnid) {
            return new Key(kind, linkReference, scope, true, linkCnid);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Key)) {
                return false;
            }
            Key key = (Key) other;
            return kindAndScope == key.kindAndScope && perLink == key.perLink && linkReference == key.linkReference &&
                linkCnid == key.linkCnid;
        }

        @Override
        public int hashCode() {
            return ((kindAndScope * 31 + (perLink ? 1 : 0)) * 31 + linkReference) * 31 + linkCnid;
        }
    }
}
