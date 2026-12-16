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
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.channels.ClosedByInterruptException;
import java.util.ArrayList;
import java.util.List;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The failures met while looking up one hard link's target: each lookup that throws is recorded here, and the next
 * lookup still runs. An interruption is not a failure: it stops the lookups at once.
 */
final class HardLinkLookupFailures {

    private static final Logger log = LoggerFactory.getLogger(HardLinkTargetLookup.class);

    private final HardLinkTargets.Kind kind;
    private final CatalogNodeId linkReference;
    private final String targetName;
    /** The failed lookups, in the order they ran; the first is the cause of the exception for a missing target. */
    private final List<IOException> failures = new ArrayList<>();
    /** The failures among {@link #failures} that were logged already, once for the volume (logged at debug level). */
    private final List<IOException> alreadyLogged = new ArrayList<>();

    /**
     * @param kind the kind of target.
     * @param linkReference the link's reference number.
     */
    HardLinkLookupFailures(HardLinkTargets.Kind kind, CatalogNodeId linkReference) {
        this.kind = kind;
        this.linkReference = linkReference;
        this.targetName = kind.nameFor(linkReference);
    }

    /**
     * Records a lookup that failed. An unchecked exception (an odd record) is wrapped in an {@link IOException}.
     *
     * @param what the lookup, in words, for the message of a wrapped exception.
     * @param failure the exception.
     * @throws IllegalStateException if the failure is an interruption (see {@link #stopIfInterrupted}).
     */
    void add(String what, Exception failure) {
        stopIfInterrupted(failure);
        failures.add(failure instanceof IOException
            ? (IOException) failure
            : new IOException("Error " + what + ": " + failure, failure));
    }

    /**
     * Stops the lookups if the thread was interrupted, or the failure is an interruption (an
     * {@link InterruptedIOException} other than a {@link SocketTimeoutException}, a {@link ClosedByInterruptException}
     * or an {@link InterruptedException}, or one of them as a cause): a lookup cut short says nothing about the
     * target. A failed listing of a private directory reads as empty, so the thread's interrupt flag
     * is checked as well.
     *
     * @param failure the failure, or {@code null} after a lookup that found nothing.
     * @throws IllegalStateException with the interruption as its cause; the thread's interrupt flag is set.
     */
    void stopIfInterrupted(Throwable failure) {
        stopIfInterrupted("hard link target " + targetName, failure);
    }

    /**
     * As {@link #stopIfInterrupted(Throwable)}, before a target is looked up.
     *
     * @param what what was being looked up, for the message.
     * @param failure the failure, or {@code null}.
     */
    static void stopIfInterrupted(String what, Throwable failure) {
        Throwable interruption = interruptionIn(failure);
        if (interruption == null && !Thread.currentThread().isInterrupted()) {
            return;
        }
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted looking up " + what,
            interruption != null ? interruption : new InterruptedException());
    }

    /**
     * @return the interruption in the failure or its causes, or {@code null}. A {@link SocketTimeoutException} is an
     *     {@link InterruptedIOException} but not an interruption: a read that timed out is an ordinary failed lookup.
     */
    private static Throwable interruptionIn(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof InterruptedIOException && !(t instanceof SocketTimeoutException) ||
                t instanceof ClosedByInterruptException || t instanceof InterruptedException) {
                return t;
            }
        }
        return null;
    }

    /**
     * Records a failure that was logged already, once for the volume: it is kept in the exception for a missing
     * target, but {@link #log} logs it at debug level only.
     *
     * @param failure the failure.
     */
    void addLogged(IOException failure) {
        failures.add(failure);
        alreadyLogged.add(failure);
    }

    /**
     * @return whether no lookup failed.
     */
    boolean isEmpty() {
        return failures.isEmpty();
    }

    /**
     * Logs each failure, when no lookup found the target of a link that then reads its own data: at warning level the
     * CNIDs and the target's name only, the link's name at debug level. A failure added with {@link #addLogged} is
     * logged at debug level only.
     */
    void log(String linkName, long linkCnid) {
        log(linkName, linkCnid, "");
    }

    /**
     * Logs each failure when a later lookup found the target: as {@link #log}, but at warning level only the first
     * time on the volume for this kind of target (a damaged catalog node on the way would otherwise warn once per
     * instance of every link), at debug level after that.
     *
     * @param memory what the volume's lookups remember.
     */
    void logFound(String linkName, long linkCnid, HardLinkLookupMemory memory) {
        boolean fresh = false;
        for (IOException failure : failures) {
            fresh |= !alreadyLogged.contains(failure);
        }
        log(linkName, linkCnid, fresh && memory.rememberFoundAfterFailure(kind)
            ? "; the target was found by a later lookup (logged once for this volume, at debug level after that)"
            : null);
    }

    /**
     * @param warningSuffix appended to a warning; {@code null} to log every failure at debug level.
     */
    private void log(String linkName, long linkCnid, String warningSuffix) {
        for (IOException failure : failures) {
            String message = "Hard link with CNID " + linkCnid + ": a lookup of its target " + targetName +
                " failed: " + failure.getMessage();
            if (warningSuffix != null && !alreadyLogged.contains(failure)) {
                log.warn(message + warningSuffix);
            } else {
                log.debug(message);
            }
            log.debug("Hard link with CNID " + linkCnid + " is named " + escape(linkName));
        }
    }

    /**
     * Makes the exception for a target that no lookup found: the first failure is its cause, the others are
     * suppressed; its message gives the reasons and each failure's message.
     *
     * @param linkName the link's name.
     * @param linkCnid the link's CNID.
     * @param reasons why the lookups that did not fail found nothing.
     */
    MissingHardLinkTargetException missing(String linkName, long linkCnid, MissingReasons reasons) {
        String described = reasons.describe(kind, linkReference);
        StringBuilder message = new StringBuilder(failures.isEmpty()
            ? "Hard link target " + targetName + " is missing"
            : "Error looking up hard link target " + targetName);
        message.append(", for: ").append(escape(linkName)).append(" (CNID ").append(linkCnid).append("): ")
            .append(described);
        String separator = described.isEmpty() ? "" : "; ";
        for (IOException failure : failures) {
            message.append(separator).append(failure.getMessage());
            separator = "; ";
        }

        MissingHardLinkTargetException exception = new MissingHardLinkTargetException(message.toString(), targetName,
            linkCnid, failures.isEmpty() ? null : failures.get(0));
        for (int i = 1; i < failures.size(); i++) {
            exception.addSuppressed(failures.get(i));
        }
        return exception;
    }

    /**
     * Escapes the control characters of a name (a carriage return, a line feed, a NUL) as a backslash, {@code u} and
     * four hexadecimal digits, as {@code Catalog} does for a key, so that a message or log line naming it cannot be
     * split into forged lines. The other characters are kept.
     *
     * @param name the name, which a damaged or crafted volume can fill with any character.
     * @return the escaped name.
     */
    static String escape(String name) {
        StringBuilder text = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isISOControl(c)) {
                text.append(String.format("\\u%04x", (int) c));
            } else {
                text.append(c);
            }
        }
        return text.toString();
    }
}
