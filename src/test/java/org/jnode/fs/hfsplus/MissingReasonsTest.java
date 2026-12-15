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

import org.jnode.fs.hfsplus.MissingReasons.Reason;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;

/**
 * {@link MissingReasons} keeps one bit per {@link Reason} in a byte, which the volume remembers per missing target.
 */
public class MissingReasonsTest
{
    @Test
    public void testEveryReasonFitsInAByte()
    {
        assertThat("a ninth reason needs a wider type than byte in MissingReasons and HardLinkLookupMemory",
            Reason.values().length, is(lessThanOrEqualTo(Byte.SIZE)));
    }

    @Test
    public void testEveryReasonSurvivesTheByte()
    {
        MissingReasons all = new MissingReasons();
        for (Reason reason : Reason.values())
        {
            all.add(reason);
        }

        MissingReasons remembered = MissingReasons.of(all.bits());

        for (Reason reason : Reason.values())
        {
            assertThat(reason.name(), remembered.has(reason), is(true));
        }
    }
}
