package org.jnode.fs.util;

import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.channels.ClosedByInterruptException;

/**
 * Tells a read that was cut short, as its thread was interrupted, from one that failed. It says nothing about the volume, so it
 * must not be remembered as a failure: the caller may read again.
 */
public final class Interruptions {

    private Interruptions() {
    }

    /**
     * Checks whether a failure, or one of its causes, is an interruption. A socket read that timed out is not one, although its
     * exception is an {@link InterruptedIOException} too.
     *
     * @param failure the failure, or {@code null}.
     * @return {@code true} if it is.
     */
    public static boolean isInterruption(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof InterruptedIOException && !(t instanceof SocketTimeoutException) ||
                t instanceof ClosedByInterruptException || t instanceof InterruptedException) {
                return true;
            }
        }
        return false;
    }
}
