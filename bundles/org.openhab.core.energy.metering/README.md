# Metering

Shows what a meter of gas, water, heat or anything else counted, and what that cost.
It reads Items and persistence only: nothing is steered and nothing is stored, and the bundle needs neither the energy model nor the engine.

## Declare a meter

Give the Item the metadata `meter`.
The value says what is metered; it is free text, and meters with the same value belong together.

```java
Number:Volume Gas_Meter   "Gas"         { meter="gas" [ price=1.05 ] }
Number:Volume Water_Meter "Cold water"  { meter="water" [ unit="l", priceItem="Water_Price" ] }
Number:VolumetricFlowRate Garden_Flow "Garden tap" { meter="water" [ reading="flow", unit="l" ] }
Number Pellet_Bags        "Pellets"     { meter="pellets" [ label="Pellet stove" ] }
```

| Key | Meaning | Default |
|-----|---------|---------|
| `reading` | `counter` for a total that only goes up, `flow` for a rate that is added up over time | `counter` |
| `unit` | the unit the use is shown in; it has to fit the Item | the unit of the Item, or what its rate adds up to |
| `price` | a fixed price for one unit | none |
| `priceItem` | an Item that holds the price for one unit; the use of a period is priced with the value the Item had when the period began | none |
| `maxAge` | for a flow: how long a reading holds at most, like `15 m` | until the next reading |
| `label` | the name of the meter | the label of the Item |

The Item has to be a Number Item, and it has to be persisted by a service that can be queried.
A flow meter needs an Item with a unit.
A declaration that cannot be read is left out and named under `warnings` in every answer.

A counter that falls by more than a tenth is taken to have begun again from zero, as after a meter was replaced.
A smaller fall is a corrected reading and counts as no use.

Only the readings at the two ends of a period are compared.
A counter that is replaced and climbs back above nine tenths of the old value within one period counts as no use, and use before a reset inside a period is not counted.
A reading that is `UNDEF` is stepped over: the last number before it counts.

The year of the overview is added up month by month, so with a `priceItem` every month is priced with the price it began with.

A flow reading holds until the next one, so when the device or openHAB is down for a while, the last rate is counted for all of that time.
With `maxAge` a reading counts for that long and no longer; the rest of a gap adds nothing, and a period no reading reaches is left out.
Set it only when the Item is persisted at least that often, for example every minute: a flow that is persisted on change alone is silent while it runs steadily, and `maxAge` would cut it short.

A plain `Number` Item, like a pulse counter, can say what one count is with `unit`.

A counter is cheap to read: one value at each edge of a period.
A flow has to be added up from every reading in the range, so prefer a counter where the device has one, and persist a flow no more often than you need.

## Read the figures

| Request | Answer |
|---------|--------|
| `GET /rest/metering` | every meter with what its Item shows now, and use and cost today, this month and this year |
| `GET /rest/metering/history?from=…&to=…` | use and cost per hour, day or month of every meter |

`from` and `to` are ISO-8601 date-times with an offset.
`interval` is `hour`, `day` or `month`; without it the range decides: hours up to two days, days up to 62 days, months beyond.
`serviceId` names the persistence service to read; without it the default one is read.

A bucket that began before `from`, or that ends after `to` or after now, has `partial: true` and covers only the part inside the range and up to now.
A figure the readings do not tell, like the use of a day before the meter existed, is left out instead of being shown as zero.

Rules and other bundles get the same figures from the `MeterUsageService`.
