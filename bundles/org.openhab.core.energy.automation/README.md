# Energy automation

Lets rules extend the energy engine for the cases its own algorithms cannot know about.
It adds the `energy` script preset, which works from every JSR223 language:

```js
// openhab-js
const { energy } = require('@runtime/energy');
```

Other languages use `scriptExtension.importPreset("energy")` and get a global `energy`.

## Override a participant for a while

`energy.override(participantId, action, durationSeconds, reason)` makes the engine do that instead of what it would have decided, until it expires (at most 24 hours) or you call `energy.release(participantId)`.

An electrical limit and a device protection (minimum on or off time) still win over an override, the limit of a capacity tariff does not, the engine still trims what does not fit the fuse, and shadow mode and the master stop still apply.
A closed level gate does not stop an override.
The override shows up in `/rest/energy/status` under `overrides`, and the decision reason reads `override by rule: <reason>`.

The action is one of `"16 A"`, `"-2000 W"`, `"2 kW"`, `"ON"`, `"OFF"`, `"mode boost"`, `"stop"` or `"hold"`.
An action the participant is not declared to take is refused at once, with the participant ids listed when the id is wrong.
So is a power or current outside the range the participant declares, or a negative one for a consumer: the call fails with an error that names the bound.
Zero is always taken; it stops a consumer and brings a battery to rest.

Two cases are left to the engine, which clamps to the declared range, or stops a device that does not run below its minimum, and says so in the decision reason: a power for a device whose range is in amperes, or the other way round, which it converts first, and an override whose participant is declared differently while it runs.
A battery takes only the kind its range is declared in, a power or a current.

Force the car to charge at 16 A for two hours when the calendar says an early departure:

```js
const { rules, triggers } = require('openhab');
const { energy } = require('@runtime/energy');

rules.JSRule({
  name: 'Early departure charge',
  triggers: [triggers.ItemStateChangeTrigger('Calendar_EarlyDeparture', 'OFF', 'ON')],
  execute: () => {
    energy.override('car', '16 A', 2 * 3600, 'early departure');
  }
});
```

Also available: `energy.evaluate()` runs a cycle now, `energy.status()` returns shadow, level, last decisions, overrides and algorithms as plain values, and `energy.participants()` lists the ids with their kind.

## Add an algorithm

`energy.registerAlgorithm(id, priority, fn)` adds an algorithm.
`fn(ctx)` gets a read-only view of the cycle and returns the decisions it proposes as `{ participant, action, reason }`.
They are optimization decisions at that priority, so arbitration, the electrical limits, shadow mode and `shadowedAlgorithms` apply as for any algorithm.
A lower priority number is stronger.
A proposal whose power or current is outside the declared range is skipped as if it had not been made, and logged at most once a minute; the other proposals of that call still count.

Keep the boiler off while the sauna runs:

```js
const { items } = require('openhab');
const { energy } = require('@runtime/energy');

energy.registerAlgorithm('sauna-blocks-boiler', 50, (ctx) => {
  if (items.getItem('Sauna_Power').numericState > 500) {
    return [{ participant: 'boiler', action: 'OFF', reason: 'sauna is running' }];
  }
  return [];
});
```

The view has `timestamp`, `level`, `gridW` (positive when exporting), `pvW`, `batteryW`, `measurementsStale`, `participants` (`id`, `kind`, `role`, `measuredW`, `ready`, `mode`, `stateOfCharge`, `setpoint`, `priority`), `prices` and `solarForecast` for the next 24 hours as slots with `start` and `end`, and `priceCurrency` and `solarForecastUnit`.
Values the engine does not know are `null`.

The engine calls the function from its own cycle, on a worker thread and under the script's lock.
It has 200 ms.
A function that throws, takes longer or cannot get the lock is skipped for that cycle and logged at most once a minute, and while a call is still running it is not called again.
When the script is unloaded or edited its algorithms are removed.
Overrides are not, they run out on their own.

A DSL action is not provided: the DSL action classes live in the model bundle, which pulls the whole Xtext stack into this one, and a DSL rule cannot hand a function to register anyway.
