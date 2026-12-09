package to.charlie.basecamp.domain.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiFunction;

/**
 * The weather at a summit, read off the model's own profile of the air above the ground.
 *
 * <p>A forecast's ground weather is for its grid cell's average height, usually well below a
 * summit. Correcting it by a fixed lapse rate, as forecasts do for a point's height, goes wrong
 * just when it matters most: under an inversion the tops are warmer than the valleys, and a
 * fixed rate cannot say whether a summit is in the cloud. So the weather is taken instead at the
 * pressure levels around the summit, each at the height the model has it at that hour, and
 * interpolated to the summit's own height between the two either side of it.
 */
final class SummitProfile {

	/**
	 * The pressure levels a summit's weather can be read at, in hectopascals, with the height
	 * each is at in the standard atmosphere. The real heights move a couple of hundred metres
	 * either way with the weather, which is why the levels chosen reach past the summit.
	 */
	static final NavigableMap<Integer, Double> LEVELS = new TreeMap<>(Map.ofEntries(
					Map.entry(1000, 110.0), Map.entry(975, 320.0), Map.entry(950, 540.0), Map.entry(925, 760.0),
					Map.entry(900, 990.0), Map.entry(850, 1460.0), Map.entry(800, 1950.0), Map.entry(700, 3010.0),
					Map.entry(600, 4210.0), Map.entry(500, 5570.0), Map.entry(400, 7180.0), Map.entry(300, 9160.0)));

	/** How far either side of a summit the levels reach, and how far past it the nearest must at least be. */
	private static final double REACH_M = 600;
	private static final double MARGIN_M = 300;

	/** Degrees per metre, for a summit above or below every height the model has weather at. */
	private static final double LAPSE_RATE = 0.0065;

	private SummitProfile() {}

	/**
	 * When a summit counts as in the cloud.
	 *
	 * @param humidity     relative humidity over water, %, at which the air at the summit's height
	 *                     counts as cloud above freezing, and its equivalent over ice below it.
	 *                     A model whose grid is fine enough to see the hills makes cloud close
	 *                     to saturation; a coarse one makes some of its grid square cloudy well
	 *                     short of it, so a coarse forecast needs a lower figure
	 * @param rainMm       mm over the hour from which rain is taken as falling from cloud that
	 *                     takes in the summit, given {@code rainHumidity}
	 * @param rainHumidity the humidity, %, alongside that rain
	 */
	record CloudRules(double humidity, double rainMm, double rainHumidity) {}

	/** For a forecast fine enough to see the hills, such as the Met Office's 2km UK model. */
	static final CloudRules FINE = new CloudRules(95, 0.5, 85);

	/** The weather at a summit, hour by hour. Any value is null where the model had nothing for it. */
	record Series(List<Long> times, List<Double> temperature, List<Double> humidity, List<Double> windSpeed,
	              List<Double> precipitation, List<Cloud> cloud) {}

	/**
	 * The cloud around a summit in one hour, from where the air in the model's profile is
	 * saturated. The profile only reaches a few hundred metres either side of the summit, so a
	 * height is null where the cloud lies beyond it.
	 *
	 * @param inCloud   whether the summit is in the cloud
	 * @param base      metres: the base of the cloud the summit is in, or else of the nearest
	 *                  above it; null where there is none up to {@code checkedTo}
	 * @param baseLower whether the cloud reaches the bottom of the profile, the ground of the
	 *                  model's grid cell, so that its base is there or somewhere lower
	 * @param topBelow  metres: the top of a layer of cloud below the summit, which then stands
	 *                  above it; null where there is none
	 * @param checkedTo metres: how high the profile goes, so how high "no cloud above" holds to
	 * @param fromRain  whether the summit is taken to be in cloud for the rain falling on it rather
	 *                  than for the air at its height, which then says nothing of the base
	 */
	record Cloud(boolean inCloud, Double base, boolean baseLower, Double topBelow, double checkedTo, boolean fromRain) {}

	/** One height of the profile, with how far its humidity is past what makes cloud there. */
	private record Saturation(double height, double excess) {}

	/** A layer of cloud, its top null where it runs past the top of the profile. */
	private record Layer(double base, Double top) {}

	/** The levels whose weather a summit of this height is read from. */
	static Set<Integer> levelsAround(final double height) {
		final Set<Integer> levels = new TreeSet<>(Comparator.reverseOrder());
		Integer below = null;
		Integer above = null;
		for (final Map.Entry<Integer, Double> level : LEVELS.descendingMap().entrySet()) {
			final double standard = level.getValue();
			if (Math.abs(standard - height) <= REACH_M) {
				levels.add(level.getKey());
			}
			if (standard <= height - MARGIN_M) {
				below = level.getKey();
			}
			if (above == null && standard >= height + MARGIN_M) {
				above = level.getKey();
			}
		}
		if (below != null) {
			levels.add(below);
		}
		levels.add(above != null ? above : LEVELS.firstKey());
		return levels;
	}

	/** Whether a forecast has the weather at every one of the levels. */
	static boolean hasLevels(final Map<String, Object> forecast, final String model, final Set<Integer> levels) {
		final Map<?, ?> hourly = forecast.get("hourly") instanceof Map<?, ?> map ? map : Map.of();
		return levels.stream().allMatch(level -> column(hourly, "geopotential_height_" + level + "hPa", model) != null);
	}

	/** {@link #at(Map, String, double, CloudRules)} for a forecast fine enough to see the hills. */
	static Series at(final Map<String, Object> forecast, final String model, final double height) {
		return at(forecast, model, height, FINE);
	}

	/** The summit's weather, hour by hour, from a forecast fetched with {@link #levelsAround} it. */
	static Series at(final Map<String, Object> forecast, final String model, final double height, final CloudRules rules) {
		final Map<?, ?> hourly = forecast.get("hourly") instanceof Map<?, ?> map ? map : Map.of();
		final List<?> times = column(hourly, "time", model);
		if (times == null) {
			return new Series(List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
		}
		final Double ground = forecast.get("elevation") instanceof Number number ? number.doubleValue() : null;

		final List<Integer> levels = LEVELS.keySet().stream()
						.filter(level -> column(hourly, "geopotential_height_" + level + "hPa", model) != null)
						.toList();

		final int hours = times.size();
		final List<Long> hourTimes = new ArrayList<>(hours);
		final List<Double> temperature = new ArrayList<>(hours);
		final List<Double> humidity = new ArrayList<>(hours);
		final List<Double> windSpeed = new ArrayList<>(hours);
		final List<Double> precipitation = new ArrayList<>(hours);
		final List<Cloud> cloud = new ArrayList<>(hours);
		for (int hour = 0; hour < hours; hour++) {
			hourTimes.add(((Number) times.get(hour)).longValue());
			final Double atSummit = read(hourly, model, levels, ground, hour, height, "temperature_2m", "temperature",
							(nearest, distance) -> nearest - LAPSE_RATE * distance);
			final Double summitHumidity = read(hourly, model, levels, ground, hour, height, "relative_humidity_2m",
							"relative_humidity", (nearest, distance) -> nearest);
			final Double rain = value(column(hourly, "precipitation", model), hour);
			temperature.add(atSummit);
			humidity.add(summitHumidity);
			windSpeed.add(read(hourly, model, levels, ground, hour, height, "wind_speed_10m", "wind_speed",
							(nearest, distance) -> nearest));
			precipitation.add(rain);

			Cloud each = cloud(hourly, model, levels, ground, hour, height, rules);
			// Steady rain falls from cloud overhead, and with the air at the summit close to
			// saturated, the summit is all but certainly in it, whatever the profile says. The
			// profile's own heights for the cloud then mean nothing.
			if (each != null && !each.inCloud() && rain != null && rain >= rules.rainMm()
							&& summitHumidity != null && summitHumidity >= cloudHumidity(atSummit, rules.rainHumidity())) {
				each = new Cloud(true, null, false, null, each.checkedTo(), true);
			}
			cloud.add(each);
		}
		return new Series(hourTimes, temperature, humidity, windSpeed, precipitation, cloud);
	}

	/** The cloud around the summit in one hour, or null where the model had no humidity for it. */
	private static Cloud cloud(final Map<?, ?> hourly, final String model, final List<Integer> levels, final Double ground,
	                           final int hour, final double height, final CloudRules rules) {
		final NavigableMap<Double, Saturation> profile = new TreeMap<>();
		final Double groundHumidity = value(column(hourly, "relative_humidity_2m", model), hour);
		if (ground != null && groundHumidity != null) {
			profile.put(ground, new Saturation(ground,
							groundHumidity - cloudHumidity(value(column(hourly, "temperature_2m", model), hour), rules.humidity())));
		}
		for (final int level : levels) {
			final Double levelHeight = value(column(hourly, "geopotential_height_" + level + "hPa", model), hour);
			final Double humidity = value(column(hourly, "relative_humidity_" + level + "hPa", model), hour);
			// Below the ground, as with every other variable.
			if (levelHeight == null || humidity == null || (ground != null && levelHeight <= ground)) {
				continue;
			}
			final Double temperature = value(column(hourly, "temperature_" + level + "hPa", model), hour);
			profile.put(levelHeight, new Saturation(levelHeight, humidity - cloudHumidity(temperature, rules.humidity())));
		}
		if (profile.isEmpty()) {
			return null;
		}

		// The layers of cloud, bottom up, each running from where the air becomes saturated to
		// where it stops being, both found between the heights either side.
		final List<Layer> layers = new ArrayList<>();
		Double base = null;
		Saturation previous = null;
		for (final Saturation point : profile.values()) {
			final boolean saturated = point.excess() >= 0;
			if (previous == null) {
				base = saturated ? point.height() : null;
			} else if (saturated != previous.excess() >= 0) {
				final double crossing = previous.height() - previous.excess() / (point.excess() - previous.excess())
								* (point.height() - previous.height());
				if (saturated) {
					base = crossing;
				} else {
					layers.add(new Layer(base, crossing));
					base = null;
				}
			}
			previous = point;
		}
		if (base != null) {
			layers.add(new Layer(base, null));
		}

		final double checkedTo = profile.lastKey();
		final double bottom = profile.firstKey();
		final List<Double> topsBelow = layers.stream()
						.map(Layer::top)
						.filter(top -> top != null && top < height)
						.toList();
		final Double topBelow = topsBelow.isEmpty() ? null : topsBelow.getLast();
		for (final Layer layer : layers) {
			if (layer.top() != null && layer.top() < height) {
				continue;
			}
			if (layer.base() <= height) {
				// Saturated at the bottom of a profile that starts above the summit puts the summit
				// in cloud whose base is somewhere below it.
				final double inCloudBase = Math.min(layer.base(), height);
				return new Cloud(true, inCloudBase, inCloudBase <= bottom, null, checkedTo, false);
			}
			return new Cloud(false, layer.base(), layer.base() <= bottom, topBelow, checkedTo, false);
		}
		return new Cloud(false, null, false, topBelow, checkedTo, false);
	}

	/**
	 * The relative humidity over water at which air at this temperature counts as cloud: the
	 * figure given above freezing, and below it the same share of saturation over ice, which is
	 * at a lower humidity over water the colder it gets, by the Magnus formulae.
	 *
	 * @param aboveFreezing the figure above freezing, %
	 */
	static double cloudHumidity(final Double temperature, final double aboveFreezing) {
		if (temperature == null || temperature >= 0) {
			return aboveFreezing;
		}
		final double overWater = Math.exp(17.62 * temperature / (243.12 + temperature));
		final double overIce = Math.exp(22.46 * temperature / (272.62 + temperature));
		return aboveFreezing * overIce / overWater;
	}


	/**
	 * One variable at the summit's height in one hour: interpolated between the heights either
	 * side of it, or carried on from the nearest where the summit is above or below them all.
	 *
	 * @param beyond the value at the summit from the nearest height's and how far above it the
	 *               summit is, negative for below
	 */
	private static Double read(final Map<?, ?> hourly, final String model, final List<Integer> levels, final Double ground,
	                           final int hour, final double height, final String groundVariable, final String levelVariable,
	                           final BiFunction<Double, Double, Double> beyond) {
		final NavigableMap<Double, Double> profile = new TreeMap<>();
		final Double atGround = value(column(hourly, groundVariable, model), hour);
		if (ground != null && atGround != null) {
			profile.put(ground, atGround);
		}
		for (final int level : levels) {
			final Double levelHeight = value(column(hourly, "geopotential_height_" + level + "hPa", model), hour);
			final Double atLevel = value(column(hourly, levelVariable + "_" + level + "hPa", model), hour);
			// A level below the ground is the model's guess at air that is not there.
			if (levelHeight == null || atLevel == null || (ground != null && levelHeight <= ground)) {
				continue;
			}
			profile.put(levelHeight, atLevel);
		}
		if (profile.isEmpty()) {
			return null;
		}

		final Map.Entry<Double, Double> below = profile.floorEntry(height);
		final Map.Entry<Double, Double> above = profile.ceilingEntry(height);
		if (below == null) {
			return beyond.apply(above.getValue(), height - above.getKey());
		}
		if (above == null) {
			return beyond.apply(below.getValue(), height - below.getKey());
		}
		if (above.getKey().equals(below.getKey())) {
			return below.getValue();
		}
		final double fraction = (height - below.getKey()) / (above.getKey() - below.getKey());
		return below.getValue() + fraction * (above.getValue() - below.getValue());
	}

	/**
	 * How cold it feels in the wind, by the wind chill index the Met Office and Environment
	 * Canada use. It only holds in the cold and the wind; outside them it is the temperature.
	 *
	 * @param windSpeed km/h
	 */
	static Double feelsLike(final Double temperature, final Double windSpeed) {
		if (temperature == null || windSpeed == null || temperature > 10 || windSpeed < 4.8) {
			return temperature;
		}
		final double wind = Math.pow(windSpeed, 0.16);
		return 13.12 + 0.6215 * temperature - 11.37 * wind + 0.3965 * temperature * wind;
	}

	/** A variable's hourly values. Asked for one model, Open-Meteo leaves its name off. */
	private static List<?> column(final Map<?, ?> hourly, final String variable, final String model) {
		final Object values = hourly.containsKey(variable) ? hourly.get(variable) : hourly.get(variable + "_" + model);
		return values instanceof List<?> list ? list : null;
	}

	private static Double value(final List<?> values, final int hour) {
		return values != null && hour < values.size() && values.get(hour) instanceof Number number ? number.doubleValue() : null;
	}
}
