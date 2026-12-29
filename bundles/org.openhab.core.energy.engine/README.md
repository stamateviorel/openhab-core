# Energy engine

Runs the energy cycle: it takes a snapshot of the site, asks every algorithm what it proposes, settles the conflicts, checks the result against the electrical limits and the declared protections of each device, and hands what is left to the actuation sink.

This page is for whoever wants to add to it.
What the engine does for a site and how a site is set up is in the user documentation.

## What a module is

A module is an OSGi bundle that registers a service the engine picks up.
Nothing has to be listed anywhere: installing the bundle adds the behaviour, removing it takes the behaviour away, and the engine keeps running either way.

| You want to | Register a | From package |
|-------------|------------|--------------|
| decide what a device does | `EnergyAlgorithm` | `org.openhab.core.energy.engine` |
| bring prices in | `EnergyPriceSource` | `org.openhab.core.energy.price` |
| bring a forecast in (solar, load, temperature) | `ForecastSeriesSource` | `org.openhab.core.energy.forecast` |
| declare devices from code instead of Item metadata | `EnergyParticipantContributor` | `org.openhab.core.energy.spi` |
| send decisions somewhere else than to Items | `ActuationSink`, chosen by its id in the setting `actuationSink` | `org.openhab.core.energy.engine` |
| show what you planned in the plan | `PlanContributor`, implemented by your algorithm class | `org.openhab.core.energy.engine.support` |
| tell the battery and the program planner to keep the grid import under a figure | `ImportAllowance`, registered next to your algorithm | `org.openhab.core.energy.engine.support` |

The modules that come with openHAB are built the same way and use nothing a third-party module cannot use:

| Bundle | Algorithms | What it adds |
|--------|------------|--------------|
| `org.openhab.core.energy.engine` | `default-surplus`, `controllable-surplus`, `mode-level` | the cycle, the limits and protections, and the surplus walk every module shares |
| `org.openhab.core.energy.planning` | `batch-window`, `demand-window` | devices that run a program or have to deliver an amount by a deadline |
| `org.openhab.core.energy.battery` | `battery` | charging and discharging a battery on prices and forecast |
| `org.openhab.core.energy.capacity` | `capacity-tariff` | tracking the billed demand peak, and limiting flexible loads to stay under it when the site asks for that |
| `org.openhab.core.energy.automation` | whatever a rule registers | the `energy` preset for rules |
| `org.openhab.core.energy.metering` | none | use and cost of gas, water and other meters; needs neither the model nor the engine |

## What an algorithm may and may not do

An algorithm is a function from the snapshot of one cycle to the decisions it proposes.

- It reads the `EnergyContext` and returns a list of `Decision`, empty when it has nothing to say.
- It does not send commands, does not block and does not wait for anything. The engine calls it on every cycle: every minute by default, and in between when a rule or a client asks for an evaluation.
- It tolerates an empty site, a device without a reading and a device that is not there.
- An algorithm that throws is skipped for that cycle and logged.

Everything else is done for it, the same for every algorithm:

1. A power or current setpoint is held against what the device declares: it is brought to the unit of the declared range, a value outside the range is clamped to it, one below the minimum of a device that stops there stops it, and a setpoint for a device that takes none, or a negative one for a consumer, is rejected.
   The reason of the decision says what was changed.
1. When two algorithms speak about the same device, the stronger one wins: first by the kind of decision (an electrical limit beats a device protection, which beats a level gate, which beats an optimization; an override and a limit for the fee of a capacity tariff rank as level gates, the override first), then by the priority number, lower first.
1. A decision for a device marked hands-off is dropped.
1. A decision that would start a device is dropped while its level gate is closed or its readiness interlock is open.
   When spare solar raises the level, the measured draw of a device behind such a gate counts as spare again, so the level does not fall because of the device it started.
   It only holds the level that was reached; to raise it further takes that much export.
1. An on/off device that declares a minimum on or off time is kept in its state until that time has passed, by a protection decision that outranks every optimization.
1. What does not fit the fuse, a phase or a limit set from outside is trimmed or dropped.
   An increase whose power cannot be derived from the declaration, such as a mode without a declared draw, is dropped while such a limit is declared, unless a device protection asks for it.
   A device in its lowest mode may still go one mode up while there is headroom, so that it is not stuck there.
   The device is named under the declaration gaps with what to declare.
   The current of a battery is counted at the nominal voltage on three phases, the worst case, because its own voltage is not declared.
1. In shadow mode, for a device that is not handed over, and for an algorithm named in `shadowedAlgorithms`, the decision is shown and not sent.

So a module proposes what would be good and leaves safety to the engine.
A decision from a module is normally an `OPTIMIZATION`.
A module that claims a stronger kind is checked against what the device itself declares, and the decision is demoted when the declaration does not back it.

Priorities in use: an override set by a rule or over REST sits at -1000, the protections at 0, the capacity tariff at 10, the built-in algorithms at 100.
A module that should win over the surplus algorithms picks a number below 100, one that should only fill what they leave picks one above.

## A module in full

The example keeps one device off while another one runs: the boiler waits while the sauna heats.

The bundle needs two dependencies, the model and the engine:

```xml
<dependency>
  <groupId>org.openhab.core.bundles</groupId>
  <artifactId>org.openhab.core.energy</artifactId>
  <version>${project.version}</version>
  <scope>provided</scope>
</dependency>
<dependency>
  <groupId>org.openhab.core.bundles</groupId>
  <artifactId>org.openhab.core.energy.engine</artifactId>
  <version>${project.version}</version>
  <scope>provided</scope>
</dependency>
```

The whole module is one class:

```java
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = "org.openhab.energy.holdoff", configurationPolicy = ConfigurationPolicy.REQUIRE)
public class HoldOffAlgorithm implements EnergyAlgorithm {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "hold-off";

    /** Stronger than the surplus algorithms at 100, weaker than the limits and protections of the engine. */
    static final int PRIORITY = 50;

    private volatile Settings settings;

    /**
     * What the site configured.
     *
     * @param running the participant that is watched
     * @param waiting the participant that is kept off
     * @param thresholdW the draw of the watched participant from which the other one waits
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Settings(String running, String waiting, double thresholdW) {

        static Settings from(Map<String, Object> properties) {
            return new Settings(ConfigValues.text(properties, "running", ""),
                    ConfigValues.text(properties, "waiting", ""),
                    ConfigValues.notNegative(properties, "threshold", 500));
        }
    }

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public HoldOffAlgorithm(Map<String, Object> properties) {
        settings = Settings.from(properties);
    }

    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = Settings.from(properties);
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        Settings now = settings;
        Optional<ParticipantState> running = context.participant(now.running());
        if (running.isEmpty() || context.participant(now.waiting()).isEmpty()) {
            return List.of();
        }
        // without a reading there is nothing to go by, and a guess would switch the other device for no reason
        if (!running.get().hasMeasurement() || running.get().measuredWatts() <= now.thresholdW()) {
            return List.of();
        }
        return List.of(Decision.of(now.waiting(), new ControlAction.Switch(false), ID, PRIORITY,
                now.running() + " is running"));
    }
}
```

Three things to notice.

- The settings live under a configuration PID of the module's own. The engine's PID and its settings page belong to the engine; a module adds its own `OH-INF/config` description when it wants a page.
- The settings are read into an immutable value and swapped as a whole, because `evaluate` runs on the engine's thread while `modified` runs on another.
- There is no check for hands-off, minimum run times or the fuse. Those are the engine's.

Configured from a file, `services/holdoff.cfg`:

```text
org.openhab.energy.holdoff:running=sauna
org.openhab.energy.holdoff:waiting=boiler
org.openhab.energy.holdoff:threshold=500
```

The test needs no engine and no OSGi, only a context built by hand:

```java
HoldOffAlgorithm algorithm = new HoldOffAlgorithm(Map.of("running", "sauna", "waiting", "boiler"));
EnergyContext context = EnergyContext.builder(Instant.now(), EnergyLevel.NORMAL)
        .participant(ParticipantState.of(sauna).withMeasuredWatts(6000))
        .participant(ParticipantState.of(boiler)).build();

assertThat(algorithm.evaluate(context).get(0).action(), is(new ControlAction.Switch(false)));
```

The class and its test are part of this bundle's tests (`src/test/java/.../engine/example`), so what is printed here compiles and passes.

## The same as a rule

A site that only needs this for itself does not need a bundle.
With `org.openhab.core.energy.automation` installed, the same algorithm is a few lines in a rule file:

```js
const { energy } = require('@runtime/energy');

energy.registerAlgorithm('hold-off', 50, (ctx) => {
  for (const p of ctx.participants) {
    if (p.id === 'sauna' && p.measuredW > 500) {
      return [{ participant: 'boiler', action: 'OFF', reason: 'sauna is running' }];
    }
  }
  return [];
});
```

Arbitration, limits, protections and shadow mode apply to it exactly as to the Java class.

Write a rule when the logic belongs to one site, reads Items the engine does not know, or is still being tried out.
Write a module when others should be able to install it, when it needs settings, state that survives a restart, a place in the plan, or more speed than a script gives: a rule function has 200 ms per cycle and is skipped when it takes longer.

## What a module can build on

Besides the model (`org.openhab.core.energy`) these packages of the engine are exported:

| Package | What is in it |
|---------|---------------|
| `org.openhab.core.energy.engine` | `EnergyAlgorithm`, `EnergyContext`, `ParticipantState`, `Decision`, `ActuationSink`, the registry of algorithms, overrides, the plan service |
| `org.openhab.core.energy.engine.support` | what the built-in modules share: unit conversions, the load an action would cause, the configured steering, battery and capacity settings, reason codes, the shared surplus walk, the ranking of the coming slots under the site's objective, the corrected solar forecast |
| `org.openhab.core.energy.engine.spi` | where the engine gets its participants and its series from |
| `org.openhab.core.energy.price`, `.forecast`, `.level`, `.objective`, `.window`, `.window.selection`, `.events` | the data the engine keeps per time slot, readable by a module and fed by sources |

Hand out power through `SharedAllocation` instead of reading the surplus yourself when the module gives surplus to devices: it is the one walk over the flexible consumers, in priority order, and a watt one algorithm gave away is not offered again by another.
Implement `NeutralOnStop` when a device of the module keeps doing what it was last told, like a battery on a setpoint, so that it is brought to rest when the engine stops steering.

State that has to survive a restart goes into a `Storage` of the module's own, obtained from the `StorageService`.

## Not built yet

These fit the same interfaces and are open for whoever needs them:

- Steering a generator: the role exists and is counted, nothing starts or stops one.
- Bidirectional charging: a car that feeds back is a battery to the model, the charger side is missing.
- Devices that negotiate over EEBus: a participant contributor per protocol. SG Ready is covered as far as mapping the energy level onto the four modes of a four-mode device; anything beyond that is not built.
- Heat pumps beyond a level signal: a planner that knows the building.
