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

import org.jnode.fs.hfsplus.catalog.CatalogNodeId;

/**
 * Why the lookups of one hard link's target found nothing, without failing: one reason per lookup that ran, kept as
 * bits so that the volume can remember a missing target in a few bytes, and described in words only when an exception
 * is made.
 */
final class MissingReasons {

    /**
     * One lookup's reason, in the order the lookups run.
     */
    enum Reason {
        /** No private directory of the kind is in the root folder. */
        NO_PRIVATE_DIRECTORY,
        /** The private directory's listing has no entry of the target's name. */
        NOT_LISTED,
        /** The entry listed under the target's name is of the wrong kind, or is the link itself. */
        LISTED_NOT_TARGET,
        /** No record of the kind, other than the link, is keyed by the target's name in the private directory. */
        NOT_KEYED,
        /** The lookup by CNID is not made for a link written before macOS 10.5. */
        NOT_LOOKED_UP_BY_CNID,
        /** No record of the kind with the CNID has the target's name. */
        NO_CNID_RECORD,
        /**
         * As {@link #NO_CNID_RECORD}, when the private directory is known (the record must be in it). When the thread
         * record puts the target in the private directory itself, the record is the one the lookup by key read, so
         * this holds too when that record is the link itself.
         */
        NO_CNID_RECORD_IN_DIRECTORY,
        /** The record with the CNID is the link itself. */
        CNID_IS_LINK;

        private int bit() {
            return 1 << ordinal();
        }

        private String describe(HardLinkTargets.Kind kind, CatalogNodeId linkReference) {
            String directory = kind.directoryName();
            String name = kind.nameFor(linkReference);
            switch (this) {
                case NO_PRIVATE_DIRECTORY:
                    return "the " + directory + " was not found";
                case NOT_LISTED:
                    return "not found in the listing of the " + directory;
                case LISTED_NOT_TARGET:
                    return "the entry listed in the " + directory + " is not a " + kind.recordName() +
                        " other than the link";
                case NOT_KEYED:
                    return "no " + kind.recordName() + " record other than the link is keyed by that name in the " +
                        directory;
                case NOT_LOOKED_UP_BY_CNID:
                    return "not looked up by CNID: the link has no hard-link-chain flag (written before macOS 10.5)";
                case NO_CNID_RECORD:
                    return "no " + kind.recordName() + " record with CNID " + linkReference.getId() + " is named " +
                        name;
                case NO_CNID_RECORD_IN_DIRECTORY:
                    return "no " + kind.recordName() + " record with CNID " + linkReference.getId() +
                        ", other than the link, is named " + name + " in the " + directory;
                default:
                    return "the record with CNID " + linkReference.getId() + " is the link's own";
            }
        }
    }

    /** The reasons, one bit per {@link Reason} by its ordinal. */
    private int bits;
    /** Whether a reason depends on the link itself (a record with the link's own CNID), not only on the target. */
    private boolean aboutTheLink;

    MissingReasons() {
    }

    private MissingReasons(int bits) {
        this.bits = bits;
    }

    /**
     * @param bits the reasons, as returned by {@link #bits()}.
     * @return the reasons.
     */
    static MissingReasons of(byte bits) {
        return new MissingReasons(bits & 0xff);
    }

    /**
     * Adds a lookup's reason.
     */
    void add(Reason reason) {
        bits |= reason.bit();
    }

    /**
     * @return whether the reason was added.
     */
    boolean has(Reason reason) {
        return (bits & reason.bit()) != 0;
    }

    /**
     * Adds a lookup's reason that holds because the record found is the link itself: another link with the same
     * reference number could find that record, so the outcome is about this link, not about the target.
     */
    void addForTheLinkItself(Reason reason) {
        add(reason);
        aboutTheLink = true;
    }

    /**
     * @return whether a lookup rejected the link itself, so that the outcome holds for this link only.
     */
    boolean isAboutTheLink() {
        return aboutTheLink;
    }

    /**
     * @return the reasons as bits, one per {@link Reason}: eight at most, so they fit in a byte, and every boxed
     *     {@link Byte} is a cached instance.
     */
    byte bits() {
        return (byte) bits;
    }

    /**
     * @return the reasons in words, in the order the lookups run, joined by "; ".
     */
    String describe(HardLinkTargets.Kind kind, CatalogNodeId linkReference) {
        StringBuilder text = new StringBuilder();
        for (Reason reason : Reason.values()) {
            if ((bits & reason.bit()) != 0) {
                text.append(text.length() == 0 ? "" : "; ").append(reason.describe(kind, linkReference));
            }
        }
        return text.toString();
    }
}
