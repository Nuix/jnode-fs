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

package org.jnode.fs.util;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.channels.ClosedByInterruptException;

/**
 * Tells a read cut short by an interruption of the thread from one that failed: the first says nothing about the data, so
 * it must not be remembered as a failure. The caller may read again.
 */
public final class Interruptions {

    private Interruptions() {
    }

    /**
     * Finds the interruption in a failure or its causes: an {@link InterruptedIOException} other than a
     * {@link SocketTimeoutException} (a read that timed out), a {@link ClosedByInterruptException} or an
     * {@link InterruptedException}.
     *
     * @param failure the failure, or {@code null}.
     * @return the interruption, or {@code null} if there is none.
     */
    public static Throwable findIn(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof InterruptedIOException && !(t instanceof SocketTimeoutException) ||
                t instanceof ClosedByInterruptException || t instanceof InterruptedException) {
                return t;
            }
        }
        return null;
    }

    /**
     * Checks whether a failure, or one of its causes, is an interruption (see {@link #findIn}). Unlike
     * {@link #isInterrupted}, it does not look at the thread's interrupt flag.
     *
     * @param failure the failure, or {@code null}.
     * @return {@code true} if it is.
     */
    public static boolean isInterruption(Throwable failure) {
        return findIn(failure) != null;
    }

    /**
     * Checks whether a read failed because the thread was interrupted.
     *
     * @param failure the failure.
     * @return {@code true} if there is an interruption in it (see {@link #findIn}), or the thread's interrupt flag is
     *     set.
     */
    public static boolean isInterrupted(Throwable failure) {
        return isInterruption(failure) || Thread.currentThread().isInterrupted();
    }

    /**
     * Throws a failure on if the thread was interrupted (see {@link #isInterrupted}), for a reader that otherwise takes
     * a failure as damage and goes on with what it has.
     *
     * @param what what was being done, for the message.
     * @param failure the failure.
     * @throws IOException if it is an interruption, with the failure as its cause.
     */
    public static void throwIfInterrupted(String what, Exception failure) throws IOException {
        if (isInterrupted(failure)) {
            throw new IOException("Interrupted " + what, failure);
        }
    }
}
