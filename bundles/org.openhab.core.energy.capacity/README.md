# Energy capacity tariff

Adds the `capacity-tariff` algorithm to the energy engine, for sites that are billed on their highest average grid import.

It adds the grid import up over each metering interval, keeps the peaks of the billing period over a restart and reports the projected average of the interval in progress, the peak billed so far and the import still allowed without raising it. The billed peak follows the configured tariff: the highest interval of the month, or the average of the highest few.

What it does when the interval in progress would end above the peak that is already billed is the site's choice (`capacityAction`):

- `limit`, the default: the battery carries the difference first, then the flexible loads are limited, the least important first. Programs with a deadline are planned so that their own rated power, added up, stays under the peak; what the rest of the house draws at that time is not counted in that plan. Loads the user put in fast mode are left alone unless the site says otherwise.
- `observe`: it only tracks and reports. Nothing is limited.

A limited load is released again when an interval has room for it, the most important load first; of equally important ones, the smaller goes first:

- One that fits beside the rest of the site runs on. What the site exports counts as room, and so does what less important loads draw: they are limited in its place. A load with a setpoint is raised to what fits. It may start at its full power, so it starts in an interval that has room for that until it is lowered; less important loads that take this room are limited first.
- One that does not fit runs at the end of every interval its minimum off time allows, for a fifth of the interval or its minimum on time at the least. Only as many less important loads are limited as that part takes, so a smaller load that fits beside it keeps running.
- One that has no room for even that stays off until the site exports or draws less, or until the longest off time it declares has passed. The reason of the limit says so, and no other load waits for it.

A load is released once in an interval at most, and its minimum on and off times are kept.

A new peak costs money and trips no fuse, so a limit gives way to a protection the device declares and to an override of a rule.
What a rule holds is left as it is, and the next load is limited in its place.

While the grid reading or another reading a limit is judged on is too old, no capacity limit is in force: the safe state of the engine then brings the steered loads down to their floor.

A value that is neither of the two limits nothing either. The engine reports it with a warning in the log and in its configuration status.

It does nothing until a tariff is chosen (`capacityTariff`, `none` by default).

The settings are part of the engine's settings.
How to write a module like this one is in the README of `org.openhab.core.energy.engine`.
