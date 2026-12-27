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
package org.openhab.core.energy.program.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.spi.ProgramSelector.ProgramListener;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.events.GroupItemStateChangedEvent;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.items.events.ItemStateChangedEvent;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.types.StringType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * Tests {@link ItemProgramSelector}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ItemProgramSelectorTest {

    private final ItemRegistry itemRegistry = mock(ItemRegistry.class);
    private final ItemProgramSelector selector = new ItemProgramSelector(itemRegistry);
    private final List<String> heard = new ArrayList<>();

    private static ItemStateChangedEvent changed(String itemName, State state) {
        return ItemEventFactory.createStateChangedEvent(itemName, state, UnDefType.NULL, null, null);
    }

    @Test
    public void theStateOfTheItemNamesTheProgram() {
        StringItem program = new StringItem("Dishwasher_Program");
        when(itemRegistry.get("Dishwasher_Program")).thenReturn(program);

        assertThat(selector.selectedProgram("Dishwasher_Program"), is(nullValue()));

        program.setState(new StringType("eco"));

        assertThat(selector.selectedProgram("Dishwasher_Program"), is("eco"));
        assertThat(selector.selectedProgram("No_Such_Item"), is(nullValue()));
    }

    @Test
    public void onlyAChangeOfAnItemThatWasAskedAboutIsReported() {
        selector.addProgramListener((itemName, program) -> heard.add(itemName + "=" + program));
        assertThat(selector.getSubscribedEventTypes(),
                containsInAnyOrder(ItemStateChangedEvent.TYPE, GroupItemStateChangedEvent.TYPE));

        selector.receive(changed("Dishwasher_Program", new StringType("eco")));

        assertThat(heard, is(empty()));

        selector.selectedProgram("Dishwasher_Program");
        selector.receive(changed("Dishwasher_Program", new StringType("eco")));
        selector.receive(changed("Some_Other_Item", new StringType("eco")));
        selector.receive(changed("Dishwasher_Program", UnDefType.UNDEF));

        assertThat(heard, contains("Dishwasher_Program=eco", "Dishwasher_Program=null"));
    }

    @Test
    public void anItemIsFollowedUntilToldToStopAndAgainOnceAskedAbout() {
        selector.addProgramListener((itemName, program) -> heard.add(itemName + "=" + program));
        selector.selectedProgram("Dishwasher_Program");
        selector.selectedProgram("Dryer_Program");

        selector.stopFollowing("Dishwasher_Program");
        selector.receive(changed("Dishwasher_Program", new StringType("eco")));
        selector.receive(changed("Dryer_Program", new StringType("cotton")));

        assertThat(heard, contains("Dryer_Program=cotton"));

        selector.selectedProgram("Dishwasher_Program");
        selector.receive(changed("Dishwasher_Program", new StringType("intensive")));

        assertThat(heard, contains("Dryer_Program=cotton", "Dishwasher_Program=intensive"));
    }

    @Test
    public void aChangeOfAGroupThatIsTheProgramItemIsReported() {
        selector.addProgramListener((itemName, program) -> heard.add(itemName + "=" + program));
        selector.selectedProgram("Dishwasher_Programs");

        selector.receive(ItemEventFactory.createGroupStateChangedEvent("Dishwasher_Programs", "Dishwasher_Program",
                new StringType("eco"), UnDefType.NULL, null, null));

        assertThat(heard, contains("Dishwasher_Programs=eco"));
    }

    @Test
    public void aRemovedListenerHearsNothingMore() {
        ProgramListener listener = (itemName, program) -> heard.add(itemName);
        selector.addProgramListener(listener);
        selector.selectedProgram("Dishwasher_Program");
        selector.removeProgramListener(listener);

        selector.receive(changed("Dishwasher_Program", new StringType("eco")));

        assertThat(heard, is(empty()));
    }
}
