# Energy planning

Adds two algorithms to the energy engine for devices that cannot simply follow the surplus.

| Algorithm | For | What it does |
|-----------|-----|--------------|
| `batch-window` | a device that runs a program once started, like a dishwasher or a washing machine | starts it once and never interrupts it. With a deadline it picks the best uninterrupted window for the runtime before the deadline, and starts when that window begins or at the latest start that still finishes in time. When no window can be placed it starts as soon as the surplus covers the device. Without a deadline it starts on surplus or after the longest wait the site configured (`batchMaxWait`). A program that declares neither a readiness Item nor a deadline gives no sign that it was loaded again: it is started once, and again only after its mode was switched off and on. That takes a mode Item, which the energy metadata does not offer for a program: without one it runs once until the engine restarts, and the engine names it under the declaration gaps. A program whose mode is off is never started. |
| `demand-window` | an on/off device that has to deliver an amount of energy by a deadline every day, like a boiler | counts what the device already drew since the previous deadline, also on spare solar, and runs what is missing in the best slots before the next one. The count is kept over a restart. |

"Best" follows the objective the site chose: cheapest, most self-consumed or least carbon.
Where every hour before the deadline has the same value, as with a fixed price, the solar forecast picks the window and the hours.
A program then does not wait for a forecast hour when spare solar measured now already covers it.
Without an objective a program is placed on the solar forecast and a demand is run as late as still delivers it.
Time the forecast does not cover counts as dark, but a forecast that shows no sun and stops more than a day before the deadline places nothing.
Under a capacity tariff that limits loads, programs with a deadline are also placed so that their rated power, added up, stays under the billed peak.
Only the programs are counted in that: what the rest of the house draws in those hours is not, and a program that is above the peak by itself takes its best window as if there were no limit.
Both algorithms show what they intend in the plan (`/rest/energy/plan`).

The settings are part of the engine's settings.
How a device declares a program or a demand is described with the `energy` metadata in the user documentation.
How to write a module like this one is in the README of `org.openhab.core.energy.engine`.
