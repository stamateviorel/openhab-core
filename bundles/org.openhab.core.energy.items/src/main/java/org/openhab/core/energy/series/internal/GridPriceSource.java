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
package org.openhab.core.energy.series.internal;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.Month;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import javax.measure.Unit;
import javax.measure.quantity.Energy;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceSource;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.GridPriceProvider;
import org.openhab.core.energy.price.PriceAdjustment;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.price.PriceDirection;
import org.openhab.core.energy.price.PriceRole;
import org.openhab.core.energy.price.TariffCalendar;
import org.openhab.core.energy.price.TariffPeriod;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.library.dimension.Currency;
import org.openhab.core.library.unit.CurrencyUnits;
import org.openhab.core.library.unit.Units;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The generic configurable grid-price provider: reads a future price series from an Item and applies the adjustments
 * a site configured. It is registered at {@code service.ranking = -2}, so any add-on publishing a series for the same
 * role outranks it.
 * <p>
 * The provider stays inert until the Item (or {@value #CONFIG_FIXED_PRICE}) and, for an Item, the
 * {@value #CONFIG_MARKET_ZONE} are set. Without {@value #CONFIG_CURRENCY} the prices are taken to be in openHAB's base
 * currency, as long as one is configured; the zone is never inferred. Adjustments are
 * applied in the order named in {@value #CONFIG_PIPELINE}. Tariff windows are written
 * {@code id;months;days;from;to;amount}, for example
 * {@code winter-day;DEC,JAN,FEB;MON,TUE,WED,THU,FRI,SAT;07:00;22:00;0.06},
 * where empty months or days mean any, and are read in the site's zone. The feed-in price, published by
 * {@link GridFeedInPriceSource}, uses the {@code feedIn} keys and shares the persistence service, currency, energy
 * unit, market zone and horizon.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EnergyPriceSource.class, configurationPid = EnergyConstants.PRICE_CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = {
        Constants.SERVICE_RANKING + ":Integer=" + EnergyPriceSource.CORE_DEFAULT_RANKING })
public class GridPriceSource implements EnergyPriceSource {

    public static final String CONFIG_ITEM = "item";
    public static final String CONFIG_PERSISTENCE_SERVICE = "persistenceService";
    public static final String CONFIG_ROLE = "role";
    public static final String CONFIG_CURRENCY = "currency";
    public static final String CONFIG_ENERGY_UNIT = "energyUnit";
    public static final String CONFIG_MARKET_ZONE = "marketZone";
    public static final String CONFIG_HORIZON_HOURS = "horizonHours";
    public static final String CONFIG_HISTORY_DAYS = "historyDays";
    public static final String CONFIG_VAT_PERCENT = "vatPercent";
    public static final String CONFIG_FIXED_FEE = "fixedFee";
    public static final String CONFIG_SCALE = "scale";
    public static final String CONFIG_TARGET_ENERGY_UNIT = "targetEnergyUnit";
    public static final String CONFIG_TARIFF_PERIODS = "tariffPeriods";
    public static final String CONFIG_TARIFF_DEFAULT = "tariffDefault";
    public static final String CONFIG_FIXED_PRICE = "fixedPrice";
    public static final String CONFIG_FEED_IN_ITEM = "feedInItem";
    public static final String CONFIG_FEED_IN_FIXED_PRICE = "feedInFixedPrice";
    public static final String CONFIG_FEED_IN_VAT_PERCENT = "feedInVatPercent";
    public static final String CONFIG_FEED_IN_FIXED_FEE = "feedInFixedFee";
    public static final String CONFIG_FEED_IN_SCALE = "feedInScale";
    public static final String CONFIG_PIPELINE = "pipeline";

    public static final Set<String> CONFIG_KEYS = Set.of(CONFIG_ITEM, CONFIG_PERSISTENCE_SERVICE, CONFIG_ROLE,
            CONFIG_CURRENCY, CONFIG_ENERGY_UNIT, CONFIG_MARKET_ZONE, CONFIG_HORIZON_HOURS, CONFIG_HISTORY_DAYS,
            CONFIG_VAT_PERCENT, CONFIG_FIXED_FEE, CONFIG_SCALE, CONFIG_TARGET_ENERGY_UNIT, CONFIG_TARIFF_PERIODS,
            CONFIG_TARIFF_DEFAULT, CONFIG_PIPELINE, CONFIG_FIXED_PRICE, CONFIG_FEED_IN_ITEM, CONFIG_FEED_IN_FIXED_PRICE,
            CONFIG_FEED_IN_VAT_PERCENT, CONFIG_FEED_IN_FIXED_FEE, CONFIG_FEED_IN_SCALE);

    /** Short enough that a tariff calendar, which renders 400 days at most, still takes the longest horizon on top. */
    static final Duration FLAT_LOOKBACK = Duration.ofDays(390);

    private static final Map<String, String> FEED_IN_KEYS = Map.of(CONFIG_FEED_IN_ITEM, CONFIG_ITEM,
            CONFIG_FEED_IN_FIXED_PRICE, CONFIG_FIXED_PRICE, CONFIG_FEED_IN_VAT_PERCENT, CONFIG_VAT_PERCENT,
            CONFIG_FEED_IN_FIXED_FEE, CONFIG_FIXED_FEE, CONFIG_FEED_IN_SCALE, CONFIG_SCALE);

    private static final Set<String> SHARED_KEYS = Set.of(CONFIG_PERSISTENCE_SERVICE, CONFIG_CURRENCY,
            CONFIG_ENERGY_UNIT, CONFIG_MARKET_ZONE, CONFIG_HORIZON_HOURS, CONFIG_HISTORY_DAYS);

    /** The most hours ahead and days back a read may reach, as the configuration description states. */
    static final int MAX_HORIZON_HOURS = 168;
    static final int MAX_HISTORY_DAYS = 62;

    private static final java.util.regex.Pattern PLAIN_NUMBER = java.util.regex.Pattern
            .compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");

    private final Logger logger = LoggerFactory.getLogger(GridPriceSource.class);
    private final ItemPriceSeriesReader reader;
    private final TimeZoneProvider timeZoneProvider;
    private final Clock clock;
    private final boolean feedIn;
    private final Supplier<Optional<Unit<Currency>>> baseCurrency;

    private volatile GridPriceConfiguration configuration = GridPriceConfiguration.unconfigured();
    private volatile boolean currencyDeclared;

    @Activate
    public GridPriceSource(@Reference PersistenceServiceRegistry persistenceServices,
            @Reference TimeZoneProvider timeZoneProvider, Map<String, Object> properties) {
        this(new ItemPriceSeriesReader(persistenceServices), timeZoneProvider, Clock.systemUTC(), properties);
    }

    GridPriceSource(ItemPriceSeriesReader reader, TimeZoneProvider timeZoneProvider, Clock clock,
            Map<String, Object> properties) {
        this(reader, timeZoneProvider, clock, properties, false);
    }

    GridPriceSource(ItemPriceSeriesReader reader, TimeZoneProvider timeZoneProvider, Clock clock,
            Map<String, Object> properties, boolean feedIn) {
        this(reader, timeZoneProvider, clock, properties, feedIn, GridPriceSource::systemBaseCurrency);
    }

    GridPriceSource(ItemPriceSeriesReader reader, TimeZoneProvider timeZoneProvider, Clock clock,
            Map<String, Object> properties, boolean feedIn, Supplier<Optional<Unit<Currency>>> baseCurrency) {
        this.reader = reader;
        this.timeZoneProvider = timeZoneProvider;
        this.clock = clock;
        this.feedIn = feedIn;
        this.baseCurrency = baseCurrency;
        applyConfiguration(properties);
    }

    /**
     * Returns the base currency openHAB is configured with (Settings, Regional Settings), empty while it has none.
     */
    static Optional<Unit<Currency>> systemBaseCurrency() {
        String code = CurrencyUnits.BASE_CURRENCY.getName();
        // "DEF" is what the unit settings report while no provider has named a currency
        if (code == null || !code.matches("[A-Z]{3}") || "DEF".equals(code)) {
            return Optional.empty();
        }
        return Optional.of(EnergyPriceUnits.currency(code));
    }

    /**
     * Returns the currency the prices are read in: the configured one, else openHAB's base currency. A configured
     * value that could not be read is not replaced, so a typo does not quietly price in another currency.
     */
    @Nullable
    Unit<Currency> effectiveCurrency() {
        Unit<Currency> configured = configuration.currency();
        if (configured != null || currencyDeclared) {
            return configured;
        }
        return baseCurrency.get().orElse(null);
    }

    @Modified
    public void modified(Map<String, Object> properties) {
        applyConfiguration(properties);
    }

    @Override
    public String getSourceId() {
        return feedIn ? "gridprice-feedin" : "gridprice";
    }

    @Override
    public PriceRole getRole() {
        return configuration.role();
    }

    @Override
    public int getServiceRanking() {
        return CORE_DEFAULT_RANKING;
    }

    @Override
    public boolean isFixed() {
        return configuration.item() == null && configuration.fixedPrice() != null;
    }

    @Override
    public Optional<EnergyPriceSeries> getSeries() {
        GridPriceConfiguration active = configuration;
        String item = active.item();
        Unit<Currency> currency = effectiveCurrency();
        ZoneId marketZone = active.marketZone();
        Double fixed = active.fixedPrice();
        if (currency == null) {
            return Optional.empty();
        }
        try {
            Instant now = clock.instant();
            Optional<EnergyPriceSeries> raw;
            if (item != null) {
                if (marketZone == null) {
                    return Optional.empty();
                }
                raw = reader.read(item, active.persistenceService(), active.lookback(), active.horizon(), currency,
                        active.energyUnit(), marketZone, active.direction(), now);
            } else if (fixed != null) {
                raw = Optional.of(flat(fixed, active, currency, now));
            } else {
                return Optional.empty();
            }
            if (raw.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(active.provider(timeZoneProvider.getTimeZone()).apply(raw.get()));
        } catch (PriceCompositionException | IllegalArgumentException e) {
            logger.warn("The grid price pipeline could not be applied to '{}': {}",
                    item == null ? "the fixed price" : item, e.getMessage());
            return Optional.empty();
        }
    }

    /** A flat price as one slot from {@link #FLAT_LOOKBACK} ago to the end of the horizon, so history finds it too. */
    private EnergyPriceSeries flat(double price, GridPriceConfiguration active, Unit<Currency> currency, Instant now) {
        PriceDirection direction = active.direction();
        Slot slot = new Slot(now.minus(FLAT_LOOKBACK), now.plus(active.horizon()), price);
        return new EnergyPriceSeries(new SlotSeries(List.of(slot), direction.sense()), currency, active.energyUnit(),
                timeZoneProvider.getTimeZone(), direction);
    }

    /**
     * Returns the pipeline as a user would read it back.
     *
     * @return the description
     */
    public String describe() {
        return configuration.provider(timeZoneProvider.getTimeZone()).describe();
    }

    private void applyConfiguration(Map<String, Object> properties) {
        Map<String, Object> view = feedIn ? feedInView(properties) : properties;
        Object declaredCurrency = view.get(CONFIG_CURRENCY);
        currencyDeclared = declaredCurrency != null && !declaredCurrency.toString().isBlank();
        configuration = GridPriceConfiguration.fromProperties(view, warning -> logger.warn("{}", warning));
        if (configuration.item() == null && configuration.fixedPrice() == null) {
            if (!feedIn) {
                logger.info("The generic grid price provider is inert; still to configure: {} or {}", CONFIG_ITEM,
                        CONFIG_FIXED_PRICE);
            }
            return;
        }
        List<String> missing = new ArrayList<>();
        if (configuration.currency() == null && (currencyDeclared || baseCurrency.get().isEmpty())) {
            missing.add(CONFIG_CURRENCY);
        }
        if (configuration.item() != null && configuration.marketZone() == null) {
            missing.add(CONFIG_MARKET_ZONE);
        }
        if (missing.isEmpty()) {
            logger.debug("Generic grid price provider reading {} as {}",
                    configuration.item() == null ? "a fixed price" : "'" + configuration.item() + "'",
                    configuration.role());
        } else {
            logger.warn("The generic grid price provider is inert; still to configure: {}. An item carries bare "
                    + "numbers and says nothing about which market's day they belong to; set the currency here or a "
                    + "base currency in the regional settings", missing);
        }
    }

    /** Maps the feed-in keys onto the import-price names and drops what only the import price has. */
    private static Map<String, Object> feedInView(Map<String, Object> properties) {
        Map<String, Object> view = new java.util.HashMap<>();
        for (String key : SHARED_KEYS) {
            Object value = properties.get(key);
            if (value != null) {
                view.put(key, value);
            }
        }
        FEED_IN_KEYS.forEach((own, shared) -> {
            Object value = properties.get(own);
            if (value != null) {
                view.put(shared, value);
            }
        });
        view.put(CONFIG_ROLE, "feedIn");
        return view;
    }

    /**
     * What the provider was configured with, parsed once so that {@link #getSeries()} does no parsing.
     *
     * @param item the Item carrying the raw prices, or {@code null} while unconfigured
     * @param persistenceService the persistence service to read from, or {@code null} for the site's default
     * @param fixedPrice a flat price to use when there is no Item, or {@code null}
     * @param role what the resulting series is
     * @param currency the currency the numbers are in, or {@code null} while unset
     * @param energyUnit the unit of energy the raw numbers are per
     * @param marketZone the market's zone, which names the delivery day, or {@code null} while unset
     * @param horizon how far ahead to read
     * @param lookback how far back to read, so that a cost over a past span can be priced, or zero
     * @param adjustments the pipeline, in the order the site named
     * @param tariffPeriods the conditional tariff windows
     * @param tariffDefault what applies where no window does
     */
    record GridPriceConfiguration(@Nullable String item, @Nullable String persistenceService,
            @Nullable Double fixedPrice, PriceRole role, @Nullable Unit<Currency> currency, Unit<Energy> energyUnit,
            @Nullable ZoneId marketZone, Duration horizon, Duration lookback, List<Step> adjustments,
            List<TariffPeriod> tariffPeriods, double tariffDefault) {

        private static final String STEP_VAT = "vat";
        private static final String STEP_FEE = "fee";
        private static final String STEP_SCALE = "scale";
        private static final String STEP_DENOMINATION = "denomination";
        private static final String STEP_TARIFF = "tariff";

        /**
         * One parsed pipeline entry.
         *
         * @param name the step's name, lower case
         * @param argument its argument, zero for a step that takes none
         */
        record Step(String name, double argument) {
        }

        /**
         * Returns the configuration of a provider nobody has set up. The market zone has no default; an absent
         * currency is filled in from openHAB's base currency when the prices are read.
         *
         * @return the unconfigured state
         */
        static GridPriceConfiguration unconfigured() {
            return new GridPriceConfiguration(null, null, null, PriceRole.SPOT, null, Units.KILOWATT_HOUR, null,
                    Duration.ofHours(48), Duration.ZERO, List.of(), List.of(), 0);
        }

        /**
         * Returns the price direction implied by the role: only the feed-in role values an exported kilowatt-hour.
         *
         * @return the direction
         */
        PriceDirection direction() {
            return role == PriceRole.FEED_IN ? PriceDirection.FEED_IN : PriceDirection.CONSUMPTION;
        }

        /**
         * Builds the pipeline this configuration describes.
         *
         * @param siteZone the site's own zone, in which the tariff windows are read
         * @return the provider
         */
        GridPriceProvider provider(ZoneId siteZone) {
            List<PriceAdjustment> steps = new ArrayList<>(adjustments.size());
            for (Step step : adjustments) {
                steps.add(build(step, siteZone));
            }
            return new GridPriceProvider("gridprice", steps);
        }

        private PriceAdjustment build(Step step, ZoneId siteZone) {
            return switch (step.name()) {
                case STEP_VAT -> new PriceAdjustment.Vat(step.argument());
                case STEP_FEE -> new PriceAdjustment.FixedFee(step.argument(), energyUnit);
                case STEP_SCALE -> new PriceAdjustment.Scale(step.argument());
                case STEP_DENOMINATION -> new PriceAdjustment.Denomination(
                        step.argument() == 1000 ? Units.MEGAWATT_HOUR : Units.KILOWATT_HOUR);
                default ->
                    new PriceAdjustment.ConditionalTariff(new TariffCalendar(siteZone, tariffPeriods, tariffDefault));
            };
        }

        /**
         * Parses the component configuration, reporting each rejected entry to {@code onWarning}.
         *
         * @param properties the component configuration
         * @param onWarning where a rejected entry is reported
         * @return the configuration
         */
        static GridPriceConfiguration fromProperties(Map<String, Object> properties,
                java.util.function.Consumer<String> onWarning) {
            GridPriceConfiguration defaults = unconfigured();
            String item = text(properties, CONFIG_ITEM);
            String service = text(properties, CONFIG_PERSISTENCE_SERVICE);
            Double fixedPrice = fixedPrice(properties, onWarning);
            PriceRole role = item == null && fixedPrice != null ? PriceRole.CONSUMPTION : defaults.role();
            String configuredRole = text(properties, CONFIG_ROLE);
            if (configuredRole != null) {
                PriceRole parsed = role(configuredRole);
                if (parsed == null) {
                    onWarning.accept("Ignoring unknown price role '" + configuredRole + "'");
                } else {
                    role = parsed;
                }
            }
            Unit<Currency> currency = null;
            String configuredCurrency = text(properties, CONFIG_CURRENCY);
            if (configuredCurrency != null) {
                try {
                    currency = EnergyPriceUnits.currency(configuredCurrency);
                } catch (IllegalArgumentException e) {
                    onWarning.accept("Ignoring currency '" + configuredCurrency + "': " + e.getMessage());
                }
            }
            Unit<Energy> energyUnit = "MWh".equalsIgnoreCase(String.valueOf(text(properties, CONFIG_ENERGY_UNIT)))
                    ? Units.MEGAWATT_HOUR
                    : Units.KILOWATT_HOUR;
            ZoneId marketZone = null;
            String configuredZone = text(properties, CONFIG_MARKET_ZONE);
            if (configuredZone != null) {
                try {
                    marketZone = ZoneId.of(configuredZone);
                } catch (java.time.DateTimeException e) {
                    onWarning.accept("Ignoring unknown market zone '" + configuredZone + "'");
                }
            }
            Duration horizon = Duration.ofHours(
                    Math.max(1, Math.min(MAX_HORIZON_HOURS, number(properties, CONFIG_HORIZON_HOURS, 48).longValue())));
            Duration lookback = Duration.ofDays(
                    Math.max(0, Math.min(MAX_HISTORY_DAYS, number(properties, CONFIG_HISTORY_DAYS, 0).longValue())));
            List<Step> pipeline = pipeline(properties, onWarning);
            List<TariffPeriod> periods = periods(properties, onWarning);
            return new GridPriceConfiguration(item, service, fixedPrice, role, currency, energyUnit, marketZone,
                    horizon, lookback, pipeline, periods, number(properties, CONFIG_TARIFF_DEFAULT, 0).doubleValue());
        }

        /**
         * Reads the pipeline. An unparseable argument or an unknown step name is warned about and dropped.
         *
         * @param properties the component configuration
         * @param onWarning where a rejected entry is reported
         * @return the parsed steps, in the order the site named
         */
        private static List<Step> pipeline(Map<String, Object> properties,
                java.util.function.Consumer<String> onWarning) {
            List<String> explicit = list(properties.get(CONFIG_PIPELINE));
            if (explicit.isEmpty()) {
                explicit = derived(properties, onWarning);
            }
            List<Step> steps = new ArrayList<>(explicit.size());
            for (String entry : explicit) {
                String[] parts = entry.split("=", 2);
                String name = parts[0].trim().toLowerCase(Locale.ROOT);
                if (!Set.of(STEP_VAT, STEP_FEE, STEP_SCALE, STEP_DENOMINATION, STEP_TARIFF).contains(name)) {
                    onWarning.accept("Ignoring unknown pipeline step '" + entry + "'; the known ones are "
                            + List.of(STEP_VAT, STEP_FEE, STEP_SCALE, STEP_DENOMINATION, STEP_TARIFF));
                    continue;
                }
                double argument = 0;
                if (parts.length == 2) {
                    String text = parts[1].trim();
                    if (!PLAIN_NUMBER.matcher(text).matches() || !Double.isFinite(Double.parseDouble(text))) {
                        onWarning.accept("Ignoring pipeline step '" + entry + "': '" + text + "' is not a number");
                        continue;
                    }
                    argument = Double.parseDouble(text);
                }
                if (STEP_DENOMINATION.equals(name) && argument != 1 && argument != 1000) {
                    onWarning.accept(
                            "Ignoring pipeline step '" + entry + "': denomination takes 1 (per kWh) or 1000 (per MWh)");
                    continue;
                }
                steps.add(new Step(name, argument));
            }
            return List.copyOf(steps);
        }

        private static List<String> derived(Map<String, Object> properties,
                java.util.function.Consumer<String> onWarning) {
            List<String> derived = new ArrayList<>();
            if (text(properties, CONFIG_SCALE) != null) {
                derived.add(STEP_SCALE + "=" + number(properties, CONFIG_SCALE, 1));
            }
            if (text(properties, CONFIG_TARGET_ENERGY_UNIT) != null) {
                derived.add(STEP_DENOMINATION + "="
                        + ("MWh".equalsIgnoreCase(String.valueOf(text(properties, CONFIG_TARGET_ENERGY_UNIT))) ? 1000
                                : 1));
            }
            if (!list(properties.get(CONFIG_TARIFF_PERIODS)).isEmpty()) {
                derived.add(STEP_TARIFF);
            }
            if (text(properties, CONFIG_VAT_PERCENT) != null) {
                derived.add(STEP_VAT + "=" + number(properties, CONFIG_VAT_PERCENT, 0));
            }
            if (text(properties, CONFIG_FIXED_FEE) != null) {
                derived.add(STEP_FEE + "=" + number(properties, CONFIG_FIXED_FEE, 0));
            }
            // only VAT against an added amount gives a different price in another order
            boolean vat = number(properties, CONFIG_VAT_PERCENT, 0).doubleValue() != 0;
            boolean added = number(properties, CONFIG_FIXED_FEE, 0).doubleValue() != 0
                    || !list(properties.get(CONFIG_TARIFF_PERIODS)).isEmpty();
            if (vat && added) {
                onWarning.accept("No '" + CONFIG_PIPELINE + "' order was configured, so the adjustments are applied as "
                        + derived + "; state the order yourself if your bill applies them differently");
            }
            return derived;
        }

        private static List<TariffPeriod> periods(Map<String, Object> properties,
                java.util.function.Consumer<String> onWarning) {
            List<TariffPeriod> periods = new ArrayList<>();
            for (String entry : list(properties.get(CONFIG_TARIFF_PERIODS))) {
                String[] parts = entry.split(";", -1);
                if (parts.length != 6) {
                    onWarning.accept(
                            "Ignoring tariff period '" + entry + "': it has to read id;months;days;from;to;amount");
                    continue;
                }
                try {
                    periods.add(new TariffPeriod(parts[0].trim(), months(parts[1]), days(parts[2]),
                            LocalTime.parse(parts[3].trim()), LocalTime.parse(parts[4].trim()),
                            Double.parseDouble(parts[5].trim())));
                } catch (IllegalArgumentException | java.time.format.DateTimeParseException e) {
                    onWarning.accept("Ignoring tariff period '" + entry + "': " + e.getMessage());
                }
            }
            return periods;
        }

        /**
         * Reads a price role, accepting the enum spelling and the camel-case one a configuration page shows.
         *
         * @param name the configured name
         * @return the role, or {@code null} when nothing matches
         */
        private static @Nullable PriceRole role(String name) {
            String normalized = name.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT);
            for (PriceRole candidate : PriceRole.values()) {
                if (candidate.name().replace("_", "").toLowerCase(Locale.ROOT).equals(normalized)) {
                    return candidate;
                }
            }
            return null;
        }

        /**
         * Reads month names, accepting both the full name and the three-letter abbreviation a bill uses.
         *
         * @param text the list separated by commas, slashes or plus signs, empty meaning every month
         * @return the months
         * @throws IllegalArgumentException if a name matches nothing
         */
        private static Set<Month> months(String text) {
            Set<Month> months = EnumSet.noneOf(Month.class);
            for (String name : text.split("[,/+]")) {
                if (name.isBlank()) {
                    continue;
                }
                String wanted = name.trim().toUpperCase(Locale.ROOT);
                Month found = null;
                for (Month candidate : Month.values()) {
                    if (candidate.name().equals(wanted)
                            || candidate.name().startsWith(wanted) && wanted.length() >= 3) {
                        found = candidate;
                        break;
                    }
                }
                if (found == null) {
                    throw new IllegalArgumentException("'" + name.trim() + "' is not a month");
                }
                months.add(found);
            }
            return months;
        }

        /**
         * Reads day names, accepting both the full name and the three-letter abbreviation.
         *
         * @param text the list separated by commas, slashes or plus signs, empty meaning every day
         * @return the days
         * @throws IllegalArgumentException if a name matches nothing
         */
        private static Set<DayOfWeek> days(String text) {
            Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
            for (String name : text.split("[,/+]")) {
                if (name.isBlank()) {
                    continue;
                }
                String wanted = name.trim().toUpperCase(Locale.ROOT);
                DayOfWeek found = null;
                for (DayOfWeek candidate : DayOfWeek.values()) {
                    if (candidate.name().equals(wanted)
                            || candidate.name().startsWith(wanted) && wanted.length() >= 3) {
                        found = candidate;
                        break;
                    }
                }
                if (found == null) {
                    throw new IllegalArgumentException("'" + name.trim() + "' is not a day of the week");
                }
                days.add(found);
            }
            return days;
        }

        private static @Nullable Double fixedPrice(Map<String, Object> properties,
                java.util.function.Consumer<String> onWarning) {
            String configured = text(properties, CONFIG_FIXED_PRICE);
            if (configured == null) {
                return null;
            }
            String plain = configured.replace(',', '.');
            if (PLAIN_NUMBER.matcher(plain).matches() && Double.isFinite(Double.parseDouble(plain))) {
                return Double.parseDouble(plain);
            }
            onWarning.accept("Ignoring fixed price '" + configured + "': it is not a number");
            return null;
        }

        private static @Nullable String text(Map<String, Object> properties, String key) {
            Object value = properties.get(key);
            if (value == null || value.toString().isBlank()) {
                return null;
            }
            return value.toString().trim();
        }

        private static Number number(Map<String, Object> properties, String key, Number fallback) {
            Object value = properties.get(key);
            if (value instanceof Number configured) {
                return Double.isFinite(configured.doubleValue()) ? configured : fallback;
            }
            if (value != null && PLAIN_NUMBER.matcher(value.toString().trim()).matches()) {
                double parsed = Double.parseDouble(value.toString().trim());
                return Double.isFinite(parsed) ? parsed : fallback;
            }
            return fallback;
        }

        private static List<String> list(@Nullable Object value) {
            List<String> entries = new ArrayList<>();
            if (value instanceof Iterable<?> iterable) {
                for (Object entry : iterable) {
                    if (!String.valueOf(entry).isBlank()) {
                        entries.add(String.valueOf(entry).trim());
                    }
                }
            } else if (value != null) {
                for (String entry : value.toString().split(",")) {
                    if (!entry.isBlank()) {
                        entries.add(entry.trim());
                    }
                }
            }
            return entries;
        }
    }
}
