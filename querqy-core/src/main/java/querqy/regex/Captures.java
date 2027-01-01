/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Copyright 2026 Querqy Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package querqy.regex;

import java.util.Arrays;

/**
 * Immutable capture positions of a matcher thread: a start and an end position per group. Setting a position
 * returns a new instance only if the position changes, so that threads share their captures until a group
 * marker actually changes them.
 */
final class Captures {

    static final Captures EMPTY = new Captures(new int[0]);

    private static final int UNSET = -1;

    // slots[2 * group] = start, slots[2 * group + 1] = end
    private final int[] slots;

    private Captures(final int[] slots) {
        this.slots = slots;
    }

    Captures withStart(final int group, final int position) {
        return with(2 * group, position);
    }

    Captures withEnd(final int group, final int position) {
        return with(2 * group + 1, position);
    }

    /**
     * @return The start position of the group, or -1 if not set
     */
    int start(final int group) {
        return get(2 * group);
    }

    /**
     * @return The end position of the group, or -1 if not set
     */
    int end(final int group) {
        return get(2 * group + 1);
    }

    private int get(final int slot) {
        return slot < slots.length ? slots[slot] : UNSET;
    }

    private Captures with(final int slot, final int position) {
        if (get(slot) == position) {
            return this;
        }
        final int[] copy;
        if (slot < slots.length) {
            copy = slots.clone();
        } else {
            copy = Arrays.copyOf(slots, Math.max(slot + 1, slots.length * 2));
            Arrays.fill(copy, slots.length, copy.length, UNSET);
        }
        copy[slot] = position;
        return new Captures(copy);
    }
}
