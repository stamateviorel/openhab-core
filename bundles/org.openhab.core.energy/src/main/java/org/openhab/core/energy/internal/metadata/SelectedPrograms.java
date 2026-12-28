/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.core.energy.internal.metadata;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.spi.ProgramSelector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The program each program Item names, for the Items a declaration names as one. Without a selector no Item names a
 * program.
 * <p>
 * A selector is asked without a lock held, so an answer can be overtaken by a change the selector reports meanwhile;
 * the change then counts.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class SelectedPrograms {

    private final Logger logger = LoggerFactory.getLogger(SelectedPrograms.class);

    private final ProgramSelector.ProgramListener listener = this::heard;
    private final Runnable changed;

    /** The Items that are followed: those in use and those being asked about. Guarded by this. */
    private final Map<String, ProgramItem> followed = new HashMap<>();

    /** The Items a declaration names now. Guarded by this. */
    private Set<String> used = Set.of();
    private @Nullable ProgramSelector selector;

    /** What is known about one followed Item. */
    private static final class ProgramItem {
        private @Nullable String program;

        /** How many changes were heard, which tells a current answer from an overtaken one. */
        private long heard;

        /** How many threads need the Item followed although no declaration in place names it yet. */
        private int asking;
    }

    /**
     * Creates it without a selector.
     *
     * @param changed called without a lock held after an Item named another program
     */
    SelectedPrograms(Runnable changed) {
        this.changed = changed;
    }

    void setSelector(ProgramSelector selector) {
        selector.addProgramListener(listener);
        use(selector);
    }

    void unsetSelector(ProgramSelector selector) {
        selector.removeProgramListener(listener);
        synchronized (this) {
            if (!selector.equals(this.selector)) {
                return;
            }
        }
        use(null);
    }

    private void use(@Nullable ProgramSelector selector) {
        List<String> programItems;
        synchronized (this) {
            this.selector = selector;
            programItems = List.copyOf(followed.keySet());
        }
        programItems.forEach(programItem -> whileFollowing(programItem, () -> {
        }));
        changed.run();
    }

    /** Returns the program a followed Item names, or {@code null} when it names none. */
    synchronized @Nullable String programOf(@Nullable String programItem) {
        ProgramItem item = programItem == null ? null : followed.get(programItem);
        return item == null ? null : item.program;
    }

    /**
     * Asks which program an Item names and then does something while the Item stays followed, which is the time to put
     * the declaration that names it in place.
     */
    void whileFollowing(String programItem, Runnable then) {
        ProgramItem item;
        synchronized (this) {
            item = Objects.requireNonNull(followed.computeIfAbsent(programItem, name -> new ProgramItem()));
            item.asking++;
        }
        try {
            ask(programItem, item);
            then.run();
        } finally {
            synchronized (this) {
                item.asking--;
                letGoOfUnused();
            }
        }
    }

    /** Lets go of every Item that is not among these and is not being asked about. */
    synchronized void useOnly(Set<String> programItems) {
        used = programItems;
        letGoOfUnused();
    }

    private void ask(String programItem, ProgramItem item) {
        boolean answered = false;
        while (!answered) {
            ProgramSelector asked;
            long heard;
            synchronized (this) {
                asked = selector;
                heard = item.heard;
            }
            String program = ask(asked, programItem);
            synchronized (this) {
                answered = Objects.equals(asked, selector);
                if (answered && heard == item.heard) {
                    item.program = program;
                }
            }
        }
    }

    /** Asks a selector which program an Item names; a selector that fails counts as naming none. */
    private @Nullable String ask(@Nullable ProgramSelector selector, String programItem) {
        if (selector == null) {
            return null;
        }
        try {
            return selector.selectedProgram(programItem);
        } catch (RuntimeException e) {
            logger.warn("Cannot tell which program item '{}' names, so none is selected: {}", programItem,
                    e.getMessage(), e);
            return null;
        }
    }

    private void heard(String programItem, @Nullable String program) {
        synchronized (this) {
            ProgramItem item = followed.get(programItem);
            if (item == null) {
                return;
            }
            item.heard++;
            item.program = program;
        }
        logger.debug("Item '{}' selects program '{}'", programItem, program);
        changed.run();
    }

    private void letGoOfUnused() {
        for (String programItem : List.copyOf(followed.keySet())) {
            ProgramItem item = followed.get(programItem);
            if (item != null && item.asking == 0 && !used.contains(programItem)) {
                followed.remove(programItem);
                stopFollowing(programItem);
            }
        }
    }

    private void stopFollowing(String programItem) {
        ProgramSelector current = selector;
        if (current != null) {
            try {
                current.stopFollowing(programItem);
            } catch (RuntimeException e) {
                logger.warn("Cannot stop following program item '{}': {}", programItem, e.getMessage(), e);
            }
        }
    }
}
