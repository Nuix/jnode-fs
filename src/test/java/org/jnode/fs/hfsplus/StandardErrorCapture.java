/*
 * $Id$
 *
 * Copyright (C) 2003-2014 JNode.org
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

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Predicate;

/**
 * Captures what is written to the standard error stream, where the tests' logger (slf4j-simple) writes, while open.
 */
final class StandardErrorCapture implements AutoCloseable
{
    private final PrintStream original = System.err;
    private final ByteArrayOutputStream captured = new ByteArrayOutputStream();

    StandardErrorCapture()
    {
        System.setErr(new PrintStream(captured, true));
    }

    /**
     * @return how many lines written so far contain all the texts.
     */
    long linesContaining(String... texts)
    {
        return linesMatching(line -> Arrays.stream(texts).allMatch(line::contains));
    }

    /**
     * @return how many lines written so far match the condition.
     */
    long linesMatching(Predicate<String> condition)
    {
        System.err.flush();
        return Arrays.stream(new String(captured.toByteArray(), StandardCharsets.UTF_8).split("\n"))
            .filter(condition)
            .count();
    }

    @Override
    public void close()
    {
        System.setErr(original);
        System.err.print(new String(captured.toByteArray(), StandardCharsets.UTF_8));
    }
}
