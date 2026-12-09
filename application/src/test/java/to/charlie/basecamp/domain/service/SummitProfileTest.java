package to.charlie.basecamp.domain.service;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class SummitProfileTest {

	private static final String MODEL = "ukmo_seamless";

	@Test
	void levelsAround_whenBritishSummit_thenLevelsEitherSideOfIt() {
		// Snowdon: 900hPa is at about its height, with a level well clear above and below.
		assertThat(SummitProfile.levelsAround(1085)).containsExactly(950, 925, 900, 850);
	}

	@Test
	void levelsAround_whenLowHill_thenFromTheLowestLevel() {
		assertThat(SummitProfile.levelsAround(300)).containsExactly(1000, 975, 950, 925);
	}

	@Test
	void levelsAround_whenAlpineSummit_thenHigherLevels() {
		assertThat(SummitProfile.levelsAround(3000)).containsExactly(800, 700, 600);
	}

	@Test
	void at_whenSummitBetweenTwoLevels_thenInterpolatedBetweenThem() {
		final Map<String, Object> forecast = forecast(400, Map.of(
						900, new double[]{1000, 4, 90, 50},
						850, new double[]{1500, 1, 100, 70}));

		final SummitProfile.Series series = SummitProfile.at(forecast, MODEL, 1250);

		assertThat(series.times()).containsExactly(0L);
		assertThat(series.temperature().getFirst()).isCloseTo(2.5, within(1e-9));
		assertThat(series.humidity().getFirst()).isCloseTo(95, within(1e-9));
		assertThat(series.windSpeed().getFirst()).isCloseTo(60, within(1e-9));
		assertThat(series.precipitation().getFirst()).isEqualTo(0.4);
	}

	/** The point of reading the levels: under an inversion the top is warmer than the valley. */
	@Test
	void at_whenInversion_thenSummitWarmerThanTheGround() {
		final Map<String, Object> forecast = forecast(200, Map.of(
						925, new double[]{800, 6, 40, 10},
						900, new double[]{1050, 5, 40, 10}));

		final SummitProfile.Series series = SummitProfile.at(forecast, MODEL, 900);

		assertThat(series.temperature().getFirst()).isCloseTo(5.6, within(1e-9));
	}

	@Test
	void at_whenSummitBetweenGroundAndFirstLevel_thenInterpolatedFromTheGround() {
		// The ground is at 400m with -1°C there; the first level above it is at 1000m.
		final Map<String, Object> forecast = forecast(400, Map.of(900, new double[]{1000, 5, 100, 40}));

		final SummitProfile.Series series = SummitProfile.at(forecast, MODEL, 700);

		assertThat(series.temperature().getFirst()).isCloseTo(2, within(1e-9));
	}

	@Test
	void at_whenLevelBelowTheGround_thenIgnored() {
		// 1000hPa is "at" 100m, under a cell whose ground is at 400m: made up by the model.
		final Map<String, Object> forecast = forecast(400, Map.of(
						1000, new double[]{100, 30, 0, 0},
						900, new double[]{1000, 5, 100, 40}));

		final SummitProfile.Series series = SummitProfile.at(forecast, MODEL, 300);

		// Below everything left, so the ground's, warmed by the lapse rate for the 100m down to the summit.
		assertThat(series.temperature().getFirst()).isCloseTo(-1 + 0.65, within(1e-9));
		assertThat(series.humidity().getFirst()).isEqualTo(80);
	}

	@Test
	void at_whenSummitAboveEveryLevel_thenCooledByTheLapseRate() {
		final Map<String, Object> forecast = forecast(400, Map.of(900, new double[]{1000, 5, 100, 40}));

		final SummitProfile.Series series = SummitProfile.at(forecast, MODEL, 1200);

		assertThat(series.temperature().getFirst()).isCloseTo(5 - 1.3, within(1e-9));
		assertThat(series.windSpeed().getFirst()).isEqualTo(40);
	}

	@Test
	void cloud_whenSummitInCloud_thenTheBaseIsWhereTheAirBecomesSaturated() {
		// Dry at the ground at 400m, saturated from the level at 1000m up.
		final Map<String, Object> forecast = forecast(400, Map.of(
						900, new double[]{1000, 5, 100, 40},
						850, new double[]{1500, 1, 100, 60}));

		final SummitProfile.Cloud cloud = SummitProfile.at(forecast, MODEL, 1250).cloud().getFirst();

		assertThat(cloud.inCloud()).isTrue();
		// Where the humidity, 80% at the ground and 100% at 1000m, reaches what makes cloud at
		// -1°C: a little under 95%.
		assertThat(cloud.base()).isCloseTo(843, within(1.0));
		assertThat(cloud.baseLower()).isFalse();
		assertThat(cloud.topBelow()).isNull();
		assertThat(cloud.checkedTo()).isEqualTo(1500);
	}

	@Test
	void cloud_whenSummitBelowTheCloud_thenTheBaseAboveIt() {
		final Map<String, Object> forecast = forecast(400, Map.of(
						900, new double[]{1000, 5, 100, 40},
						850, new double[]{1500, 1, 100, 60}));

		final SummitProfile.Cloud cloud = SummitProfile.at(forecast, MODEL, 700).cloud().getFirst();

		assertThat(cloud.inCloud()).isFalse();
		assertThat(cloud.base()).isCloseTo(843, within(1.0));
	}

	/** Valley cloud under an inversion, with the summit standing clear above it. */
	@Test
	void cloud_whenSummitAboveTheCloud_thenTheTopsBelowIt() {
		final Map<String, Object> forecast = forecast(200, 5, 100, Map.of(
						925, new double[]{800, 6, 100, 10},
						900, new double[]{1050, 5, 40, 10}));

		final SummitProfile.Cloud cloud = SummitProfile.at(forecast, MODEL, 1100).cloud().getFirst();

		assertThat(cloud.inCloud()).isFalse();
		assertThat(cloud.base()).isNull();
		// Saturated at 800m, 40% at 1050m: the cloud runs out a twelfth of the way between.
		assertThat(cloud.topBelow()).isCloseTo(800 + 250.0 / 12, within(0.5));
		assertThat(cloud.checkedTo()).isEqualTo(1050);
	}

	/** Saturated right down to the model's ground: the base is there or somewhere below. */
	@Test
	void cloud_whenSaturatedDownToTheGround_thenTheBaseIsTheGroundOrLower() {
		final Map<String, Object> forecast = forecast(640, 7, 100, Map.of(
						900, new double[]{1000, 5, 100, 40},
						850, new double[]{1500, 1, 100, 60}));

		final SummitProfile.Cloud cloud = SummitProfile.at(forecast, MODEL, 950).cloud().getFirst();

		assertThat(cloud.inCloud()).isTrue();
		assertThat(cloud.base()).isEqualTo(640);
		assertThat(cloud.baseLower()).isTrue();
	}

	/** Roys Peak as the Met Office's global model had it: 92% at the top, in heavy rain. */
	@Test
	void cloud_whenCoarseForecastAndHumidAboveItsThreshold_thenInCloud() {
		final Map<String, Object> forecast = forecast(361, 8, 71, Map.of(
						850, new double[]{1400, 2, 92, 40},
						800, new double[]{1890, -1, 92, 50}));

		assertThat(SummitProfile.at(forecast, MODEL, 1578).cloud().getFirst().inCloud()).isFalse();
		assertThat(SummitProfile.at(forecast, MODEL, 1578, new SummitProfile.CloudRules(85, 0.5, 85))
						.cloud().getFirst().inCloud()).isTrue();
	}

	@Test
	void cloud_whenRainingAndNearlySaturated_thenInCloudFromTheRain() {
		// 90% at the summit: short of cloud by the humidity alone, but in 2mm of rain.
		final Map<String, Object> forecast = forecast(400, 5, 80, Map.of(
						900, new double[]{1000, 4, 90, 40},
						850, new double[]{1500, 1, 90, 60}), 2.0);

		final SummitProfile.Cloud cloud = SummitProfile.at(forecast, MODEL, 1250).cloud().getFirst();

		assertThat(cloud.inCloud()).isTrue();
		assertThat(cloud.fromRain()).isTrue();
		assertThat(cloud.base()).isNull();
	}

	@Test
	void cloud_whenOnlyDrizzle_thenNotInCloudFromTheRain() {
		final Map<String, Object> forecast = forecast(400, 5, 80, Map.of(
						900, new double[]{1000, 4, 90, 40},
						850, new double[]{1500, 1, 90, 60}), 0.2);

		assertThat(SummitProfile.at(forecast, MODEL, 1250).cloud().getFirst().inCloud()).isFalse();
	}

	@Test
	void cloudHumidity_whenBelowFreezing_thenLowerAsItGetsColder() {
		assertThat(SummitProfile.cloudHumidity(5.0, 95)).isEqualTo(95);
		assertThat(SummitProfile.cloudHumidity(null, 95)).isEqualTo(95);
		assertThat(SummitProfile.cloudHumidity(-10.0, 95)).isCloseTo(86.0, within(0.2));
		assertThat(SummitProfile.cloudHumidity(-20.0, 95)).isCloseTo(78.0, within(0.5));
		assertThat(SummitProfile.cloudHumidity(-10.0, 85)).isCloseTo(77.0, within(0.2));
	}

	@Test
	void hasLevels_whenALevelIsMissing_thenFalse() {
		final Map<String, Object> forecast = forecast(400, Map.of(900, new double[]{1000, 5, 100, 40}));

		assertThat(SummitProfile.hasLevels(forecast, MODEL, Set.of(900))).isTrue();
		assertThat(SummitProfile.hasLevels(forecast, MODEL, Set.of(900, 850))).isFalse();
	}

	@Test
	void feelsLike_whenColdAndWindy_thenColderThanTheTemperature() {
		assertThat(SummitProfile.feelsLike(0.0, 40.0)).isCloseTo(-7.4, within(0.1));
	}

	@Test
	void feelsLike_whenWarmOrCalm_thenTheTemperature() {
		assertThat(SummitProfile.feelsLike(15.0, 40.0)).isEqualTo(15.0);
		assertThat(SummitProfile.feelsLike(0.0, 2.0)).isEqualTo(0.0);
		assertThat(SummitProfile.feelsLike(null, 2.0)).isNull();
	}

	/**
	 * One hour of a forecast as Open-Meteo sends it for one model. The ground is at the height
	 * given, at -1°C, 80% humidity and 20km/h wind with 0.4mm of rain; each level is
	 * {height, temperature, humidity, wind}.
	 */
	private static Map<String, Object> forecast(final double ground, final Map<Integer, double[]> levels) {
		return forecast(ground, -1, 80, levels);
	}

	/** The same with the ground's temperature and humidity given. */
	private static Map<String, Object> forecast(final double ground, final double groundTemperature,
	                                            final double groundHumidity, final Map<Integer, double[]> levels) {
		return forecast(ground, groundTemperature, groundHumidity, levels, 0.4);
	}

	/** The same with the rain given, mm over the hour. */
	private static Map<String, Object> forecast(final double ground, final double groundTemperature,
	                                            final double groundHumidity, final Map<Integer, double[]> levels,
	                                            final double rain) {
		final Map<String, Object> hourly = new HashMap<>();
		hourly.put("time", List.of(0L));
		hourly.put("temperature_2m", List.of(groundTemperature));
		hourly.put("relative_humidity_2m", List.of(groundHumidity));
		hourly.put("wind_speed_10m", List.of(20.0));
		hourly.put("precipitation", List.of(rain));
		levels.forEach((level, values) -> {
			hourly.put("geopotential_height_" + level + "hPa", List.of(values[0]));
			hourly.put("temperature_" + level + "hPa", List.of(values[1]));
			hourly.put("relative_humidity_" + level + "hPa", List.of(values[2]));
			hourly.put("wind_speed_" + level + "hPa", List.of(values[3]));
		});
		final Map<String, Object> forecast = new HashMap<>();
		forecast.put("elevation", ground);
		forecast.put("utc_offset_seconds", 0);
		forecast.put("hourly", hourly);
		return forecast;
	}
}
