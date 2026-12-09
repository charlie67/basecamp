package to.charlie.basecamp.infrastructure.rest.client;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import to.charlie.basecamp.configuration.OpenMeteoProperties;

import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

/**
 * Open-Meteo's forecast and air quality APIs. The responses are handed back as the JSON they
 * arrived as: what is in them depends on which models were asked for, since every variable comes
 * back once per model with the model's name appended, and the caller caches them whole.
 */
@Component
public class OpenMeteoApiClient {

	private static final ParameterizedTypeReference<Map<String, Object>> ONE_LOCATION =
					new ParameterizedTypeReference<>() {};
	private static final ParameterizedTypeReference<List<Map<String, Object>>> MANY_LOCATIONS =
					new ParameterizedTypeReference<>() {};

	private static final String LOCAL_VARIABLES = "cloud_cover_low,cloud_cover_mid,cloud_cover_high,"
					+ "relative_humidity_2m,visibility,precipitation,pressure_msl";
	private static final int LOCAL_VARIABLE_COUNT = LOCAL_VARIABLES.split(",").length;

	/** What a summit's weather is read from: the ground's, and the same at each pressure level. */
	public static final String PROFILE_GROUND_VARIABLES = "temperature_2m,relative_humidity_2m,wind_speed_10m,precipitation";
	public static final List<String> PROFILE_LEVEL_VARIABLES =
					List.of("temperature", "relative_humidity", "wind_speed", "geopotential_height");

	private final RestClient restClient;
	private final OpenMeteoProperties properties;
	private final MeterRegistry meterRegistry;

	public OpenMeteoApiClient(final OpenMeteoProperties properties, final ObservationRegistry observationRegistry,
	                          final MeterRegistry meterRegistry) {
		this.properties = properties;
		this.meterRegistry = meterRegistry;

		// Its own client rather than the shared one, which has no timeouts: a forecast is fetched
		// while a request waits on it, so a stalled upstream must fail rather than hang.
		final SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
		requestFactory.setConnectTimeout(Duration.ofSeconds(5));
		requestFactory.setReadTimeout(Duration.ofSeconds(20));
		this.restClient = RestClient.builder()
						.requestFactory(requestFactory)
						.observationRegistry(observationRegistry)
						.build();
	}

	/**
	 * Everything the score needs at the point itself, plus one daily variable: its sunset or
	 * sunrise times. Times are unix seconds, and the days are the point's own local ones.
	 */
	public Map<String, Object> getForecast(final double lat, final double lon, final List<String> models, final int days,
	                                       final String daily) {
		return getLocal(properties.getForecastUrl(), lat, lon, models, Days.next(days), daily);
	}

	/**
	 * {@link #getForecast} for days already past, from {@code start} to {@code end} inclusive,
	 * as the point's own local days. A model with nothing that far back answers with nulls.
	 */
	public Map<String, Object> getPastForecast(final double lat, final double lon, final List<String> models,
	                                           final LocalDate start, final LocalDate end, final String daily) {
		return getLocal(properties.getHistoricalForecastUrl(), lat, lon, models, Days.between(start, end), daily);
	}

	private Map<String, Object> getLocal(final String url, final double lat, final double lon, final List<String> models,
	                                     final Days days, final String daily) {
		recordCalls("forecast", 1, LOCAL_VARIABLE_COUNT + 1, models.size(), days.count());
		return restClient.get()
						.uri(url + "?latitude={lat}&longitude={lon}&hourly={hourly}&daily={daily}"
										+ "&timezone=auto&timeformat=unixtime&models={models}" + days.query(),
										lat, lon, LOCAL_VARIABLES, daily, String.join(",", models))
						.retrieve()
						.body(ONE_LOCATION);
	}

	/**
	 * The same as {@link #getForecast} for one model at many points at once, in the order
	 * given, with both the sunset and the sunrise times: the weather is the same for either,
	 * so one answer serves both. Each point's days are its own local ones.
	 */
	public List<Map<String, Object>> getForecasts(final List<double[]> points, final String model, final int days) {
		return getForecasts(properties.getForecastUrl(), points, model, Days.next(days));
	}

	/** {@link #getForecasts} for days already past, from {@code start} to {@code end} inclusive. */
	public List<Map<String, Object>> getPastForecasts(final List<double[]> points, final String model,
	                                                  final LocalDate start, final LocalDate end) {
		return getForecasts(properties.getHistoricalForecastUrl(), points, model, Days.between(start, end));
	}

	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> getForecasts(final String url, final List<double[]> points, final String model,
	                                               final Days days) {
		recordCalls("forecast", points.size(), LOCAL_VARIABLE_COUNT + 2, 1, days.count());
		final Object body = restClient.get()
						.uri(url + "?latitude={lats}&longitude={lons}&hourly={hourly}&daily=sunset,sunrise"
										+ "&timezone=auto&timeformat=unixtime&models={model}" + days.query(),
										coordinates(points, point -> point[0]), coordinates(points, point -> point[1]),
										LOCAL_VARIABLES, model)
						.retrieve()
						.body(Object.class);
		// Asked for a single location, Open-Meteo answers with an object rather than a list.
		if (body instanceof List<?> list) {
			return (List<Map<String, Object>>) list;
		}
		if (body instanceof Map<?, ?> map) {
			return List.of((Map<String, Object>) map);
		}
		throw new RestClientException("Unexpected forecast response from Open-Meteo");
	}

	/**
	 * Low and mid cloud at each of the given points, in the order given. Always more than one
	 * point: asked for a single location, Open-Meteo answers with an object rather than a list.
	 */
	public List<Map<String, Object>> getCloud(final List<double[]> points, final List<String> models, final int days) {
		return getCloud(properties.getForecastUrl(), points, models, Days.next(days));
	}

	/** {@link #getCloud} for days already past, which are UTC days here rather than local ones. */
	public List<Map<String, Object>> getPastCloud(final List<double[]> points, final List<String> models,
	                                              final LocalDate start, final LocalDate end) {
		return getCloud(properties.getHistoricalForecastUrl(), points, models, Days.between(start, end));
	}

	private List<Map<String, Object>> getCloud(final String url, final List<double[]> points, final List<String> models,
	                                           final Days days) {
		recordCalls("forecast", points.size(), 2, models.size(), days.count());
		return restClient.get()
						.uri(url + "?latitude={lats}&longitude={lons}&hourly=cloud_cover_low,cloud_cover_mid"
										+ "&timeformat=unixtime&models={models}" + days.query(),
										coordinates(points, point -> point[0]), coordinates(points, point -> point[1]),
										String.join(",", models))
						.retrieve()
						.body(MANY_LOCATIONS);
	}

	/**
	 * The weather at the ground and at each of the given pressure levels, for one model at many
	 * points at once, in the order given. The ground's is the grid cell's own, at its own
	 * average height, which comes back as {@code elevation}: Open-Meteo would otherwise correct
	 * it to the terrain's height at the point with a fixed lapse rate, which is the very thing
	 * the levels are there to do better than. Times are unix seconds, starting at the first
	 * point's local midnight.
	 *
	 * @param levels hectopascals, each of which Open-Meteo has the model's weather at
	 */
	@SuppressWarnings("unchecked")
	public List<Map<String, Object>> getProfiles(final List<double[]> points, final String model,
	                                             final List<Integer> levels, final int days) {
		final StringBuilder hourly = new StringBuilder(PROFILE_GROUND_VARIABLES);
		for (final int level : levels) {
			for (final String variable : PROFILE_LEVEL_VARIABLES) {
				hourly.append(',').append(variable).append('_').append(level).append("hPa");
			}
		}
		final Days span = Days.next(days);
		recordCalls("forecast", points.size(), PROFILE_GROUND_VARIABLES.split(",").length
						+ levels.size() * PROFILE_LEVEL_VARIABLES.size(), 1, span.count());
		final Object body = restClient.get()
						.uri(properties.getForecastUrl() + "?latitude={lats}&longitude={lons}&hourly={hourly}&elevation={elevations}"
										+ "&timezone=auto&timeformat=unixtime&models={model}" + span.query(),
										coordinates(points, point -> point[0]), coordinates(points, point -> point[1]),
										hourly.toString(), String.join(",", Collections.nCopies(points.size(), "nan")), model)
						.retrieve()
						.body(Object.class);
		if (body instanceof List<?> list) {
			return (List<Map<String, Object>>) list;
		}
		if (body instanceof Map<?, ?> map) {
			return List.of((Map<String, Object>) map);
		}
		throw new RestClientException("Unexpected forecast response from Open-Meteo");
	}

	/** The terrain's height at each of the points, in metres, in the order given. At most 100 at once. */
	public List<Double> getElevations(final List<double[]> points) {
		recordCalls("elevation", points.size(), 1, 1, 1);
		final Map<String, Object> body = restClient.get()
						.uri(properties.getElevationUrl() + "?latitude={lats}&longitude={lons}",
										coordinates(points, point -> point[0]), coordinates(points, point -> point[1]))
						.retrieve()
						.body(ONE_LOCATION);
		if (body == null || !(body.get("elevation") instanceof List<?> elevations) || elevations.size() != points.size()) {
			throw new RestClientException("Unexpected elevation response from Open-Meteo");
		}
		return elevations.stream().map(each -> each instanceof Number number ? number.doubleValue() : null).toList();
	}

	/**
	 * Aerosol optical depth, which comes from one atmospheric model whichever weather models the
	 * forecast uses.
	 */
	public Map<String, Object> getAerosols(final double lat, final double lon, final int days) {
		return getAerosols(lat, lon, Days.next(days));
	}

	/** {@link #getAerosols} for days already past, as UTC days. The same API serves both. */
	public Map<String, Object> getPastAerosols(final double lat, final double lon, final LocalDate start,
	                                           final LocalDate end) {
		return getAerosols(lat, lon, Days.between(start, end));
	}

	private Map<String, Object> getAerosols(final double lat, final double lon, final Days days) {
		recordCalls("air_quality", 1, 1, 1, days.count());
		return restClient.get()
						.uri(properties.getAirQualityUrl() + "?latitude={lat}&longitude={lon}&hourly=aerosol_optical_depth"
										+ "&timeformat=unixtime" + days.query(),
										lat, lon)
						.retrieve()
						.body(ONE_LOCATION);
	}

	/**
	 * Counts a request against Open-Meteo's allowance the way Open-Meteo says it does, as near
	 * as it says: every location is a call, and one location is several once it asks for more
	 * than 10 variables or more than 2 weeks, in fractions. Each model sends every variable
	 * back again, so variables are counted once per model. Open-Meteo publishes no exact
	 * formula, so this is an estimate. Counted whether or not the request succeeds.
	 */
	private void recordCalls(final String api, final int locations, final int variables, final int models,
	                         final int days) {
		Counter.builder("basecamp.openmeteo.calls")
						.description("Estimated Open-Meteo API calls, as counted against its rate limits")
						.tag("api", api)
						.register(meterRegistry)
						.increment(calls(locations, variables, models, days));
		Counter.builder("basecamp.openmeteo.locations")
						.description("Locations asked of Open-Meteo")
						.tag("api", api)
						.register(meterRegistry)
						.increment(locations);
	}

	static double calls(final int locations, final int variables, final int models, final int days) {
		return locations * Math.max(1, variables * models / 10.0) * Math.max(1, days / 14.0);
	}

	/**
	 * Which days a request is for: the next few from today, or a run of dates. The dates are
	 * ISO dates, which need no escaping, so they go into the query as they are.
	 */
	private record Days(String query, int count) {

		static Days next(final int days) {
			return new Days("&forecast_days=" + days, days);
		}

		static Days between(final LocalDate start, final LocalDate end) {
			return new Days("&start_date=" + start + "&end_date=" + end, (int) ChronoUnit.DAYS.between(start, end) + 1);
		}
	}

	private static String coordinates(final List<double[]> points, final ToDoubleFunction<double[]> axis) {
		return points.stream()
						.map(point -> String.format(Locale.ROOT, "%.4f", axis.applyAsDouble(point)))
						.collect(Collectors.joining(","));
	}
}
