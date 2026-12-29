# Energy battery

Adds the `battery` algorithm to the energy engine.
It steers every home battery that declares a control Item; a battery without one manages itself and is only read.

What it does, from the least to the most a site can ask for:

- Self consumption, always: the battery takes the solar surplus the site would export and covers the load it would import. It never exports from the battery and never imports to charge it.
- A reserve: below the configured state of charge it does not discharge, unless the power budget of the site needs the battery, and above the configured maximum it does not charge. The reserve can come from an Item.
- Prices, when the site turns that on and the battery reports its state of charge, its capacity is configured and a day of house load has been learned: the battery holds its charge through cheap hours and, when grid charging is allowed, charges in the cheapest hours. It only moves energy between two slots when the price difference, after the losses of the battery, is at least the configured spread.
- The import limit: the battery discharges to hold the grid import under the power budget of the site, also when it is at its reserve or held back for the price, because that budget protects the fuse.
  It carries a coming peak under a capacity tariff in the same way, but only down to its reserve, and an override of a rule outranks it: that is about money.

To plan ahead it uses the price series, the solar forecast as corrected by what the installation produced so far today, and what the house usually draws in each quarter of an hour, learned separately for working days and weekends from the site's own readings and kept over a restart.
What it intends is shown in the plan (`/rest/energy/plan`).

A change of the setpoint waits for the configured step and minimum interval. What protects the battery or the power budget of the site is sent at once, whatever the reason of the plan is.
A setpoint that the control Item does not show, because it was lost or because the device rounds or clamps it, is sent again once the minimum interval has passed. That repetition gives way to an override.
What the power budget needs does not: while the site would import more than its budget without the battery, the setpoint is held at or below what the budget accepts.
An override that asks for at least that discharge stands, and any other one has to wait until the site fits its budget without the battery.
While an override holds the battery, the budget takes no more discharge than it needs, and a charge the override asked for is only cut back.

When the readings are unusable for too long, and when the engine stops steering, the battery is sent back to neutral instead of being left on its last setpoint.

The settings are part of the engine's settings.
How to write a module like this one is in the README of `org.openhab.core.energy.engine`.
