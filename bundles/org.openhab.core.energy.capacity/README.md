# Energy capacity tariff

Adds the `capacity-tariff` algorithm to the energy engine, for sites that are billed on their highest average grid import.

It adds the grid import up over each metering interval, keeps the peaks of the billing period over a restart and reports the projected average of the interval in progress, the peak billed so far and the import still allowed without raising it. The billed peak follows the configured tariff: the highest interval of the month, or the average of the highest few.

What it does when the interval in progress would end above the peak that is already billed is the site's choice (`capacityAction`):

- `limit`, the default: the battery carries the difference first, then the flexible loads are limited, the least important first, until the interval ends. A limit is carried into the next interval while that has no room for the load, so that a load is not released and limited again every interval. What the site exports counts as room. A load that is larger than a whole interval allows runs for the part of each interval that fits, or at the lowest setpoint that does. One whose minimum on time is longer than that part stays off until the site exports or draws less, or until the longest off time it declares has passed; the reason of the limit says so, and less important loads that fit are released in its place. Programs with a deadline are planned so that their own rated power, added up, stays under the peak; what the rest of the house draws at that time is not counted in that plan. Loads the user put in fast mode are left alone unless the site says otherwise.
- `observe`: it only tracks and reports. Nothing is limited.

A new peak costs money and trips no fuse, so a limit gives way to a protection the device declares and to an override of a rule.
What a rule holds is left as it is, and the next load is limited in its place.

While the grid reading or another reading a limit is judged on is too old, no capacity limit is in force: the safe state of the engine then brings the steered loads down to their floor.

A value that is neither of the two limits nothing either. The engine reports it with a warning in the log and in its configuration status.

It does nothing until a tariff is chosen (`capacityTariff`, `none` by default).

The settings are part of the engine's settings.
How to write a module like this one is in the README of `org.openhab.core.energy.engine`.
