package to.charlie.basecamp.domain.service;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.configuration.SunsetProperties;
import to.charlie.basecamp.domain.model.SunEvent;
import to.charlie.basecamp.domain.model.dto.sunset.SunsetDay;
import to.charlie.basecamp.domain.model.dto.sunset.SunsetForecastResponse;
import to.charlie.basecamp.domain.model.dto.sunset.SunsetModelForecast;
import to.charlie.basecamp.domain.model.entity.SunsetCellId;
import to.charlie.basecamp.domain.model.entity.SunsetHistoryEntity;
import to.charlie.basecamp.domain.model.entity.SunsetHistoryId;
import to.charlie.basecamp.domain.model.entity.SunsetWeatherEntity;
import to.charlie.basecamp.infrastructure.dal.repository.SunsetHistoryRepository;
import to.charlie.basecamp.infrastructure.dal.repository.SunsetWeatherRepository;
import to.charlie.basecamp.infrastructure.rest.client.OpenMeteoApiClient;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.springframework.http.HttpStatus.BAD_GATEWAY;

/**
 * How good the next few sunsets or sunrises at a point are likely to be, according to each of
 * the configured weather models, or how good one in the past would have been.
 *
 * <p>The weather is fetched once per grid cell and event for all the models together and cached; the
 * scores are worked out from it on every request.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SunsetService {

	static final int FORECAST_DAYS = 3;
	// The air quality forecast runs out sooner than the weather one.
	private static final int AIR_QUALITY_MAX_DAYS = 5;

	private final OpenMeteoApiClient openMeteoApiClient;
	private final SunsetWeatherRepository sunsetWeatherRepository;
	private final SunsetHistoryRepository sunsetHistoryRepository;
	private final SunsetScorer sunsetScorer;
	private final SunsetProperties sunsetProperties;
	private final MeterRegistry meterRegistry;

	public SunsetForecastResponse getForecast(final SunEvent event, final double lat, final double lon) {
		final SunsetCellId cell = SunsetCellId.containing(lat, lon, event);
		final Optional<SunsetWeatherEntity> cached = cached(cell);
		countCache(meterRegistry, "point", "hit", cached.isPresent() ? 1 : 0);
		countCache(meterRegistry, "point", "miss", cached.isPresent() ? 0 : 1);
		final SunsetWeatherEntity weather = cached.orElseGet(() -> fetch(cell));

		final Map<String, Object> forecast = weather.getForecast();
		final int utcOffsetSeconds = ((Number) forecast.get("utc_offset_seconds")).intValue();
		return new SunsetForecastResponse(cell.lat(), cell.lon(), utcOffsetSeconds, weather.getFetchedAt(),
						SunsetScorer.PATH_POINTS_KM, score(cell, forecast, dates(forecast), weather.getPath(), weather.getAerosols()));
	}

	/**
	 * How one past day's sunset or sunrise at a point would have scored, from what each model
	 * forecast for it at the time. The same scoring as {@link #getForecast}, for a single day.
	 *
	 * @param date the local day at the point, which must be over: its weather is cached for good
	 */
	public SunsetForecastResponse getPast(final SunEvent event, final double lat, final double lon, final LocalDate date) {
		final SunsetCellId cell = SunsetCellId.containing(lat, lon, event);
		final SunsetHistoryId id = SunsetHistoryId.of(cell, date);
		// Kept for good: a past day's weather never changes. Only a change to the models refetches.
		final Optional<SunsetHistoryEntity> cached = sunsetHistoryRepository.findById(id)
						.filter(weather -> weather.getModels().equals(modelsKey()));
		countCache(meterRegistry, "history", "hit", cached.isPresent() ? 1 : 0);
		countCache(meterRegistry, "history", "miss", cached.isPresent() ? 0 : 1);
		final SunsetHistoryEntity weather = cached.orElseGet(() -> fetchPast(id, cell));

		final Map<String, Object> forecast = weather.getForecast();
		final List<SunsetModelForecast> models = score(cell, forecast, List.of(date), weather.getPath(), weather.getAerosols());
		return new SunsetForecastResponse(cell.lat(), cell.lon(), offsetOn(forecast, date), weather.getFetchedAt(),
						SunsetScorer.PATH_POINTS_KM, models);
	}

	/**
	 * Every configured model's score for each of the given days.
	 *
	 * @param scored the days to score, each one of the forecast's own days
	 * @param path   cloud toward the sun for each of {@code scored} in turn, nearest point first
	 */
	private List<SunsetModelForecast> score(final SunsetCellId cell, final Map<String, Object> forecast,
	                                        final List<LocalDate> scored, final List<Map<String, Object>> path,
	                                        final Map<String, Object> aerosolResponse) {
		final SunEvent event = cell.getEvent();
		final List<LocalDate> dates = dates(forecast);
		final WeatherSeries aerosols = WeatherSeries.of(aerosolResponse, null);
		final int pathPoints = SunsetScorer.PATH_POINTS_KM.size();

		final List<SunsetModelForecast> models = new ArrayList<>();
		for (final String model : sunsetProperties.getModels()) {
			final WeatherSeries local = WeatherSeries.of(forecast, model);
			final List<Number> sunsets = times(forecast, event, model);
			final List<SunsetDay> days = new ArrayList<>();

			for (int i = 0; i < scored.size() && local != null && sunsets != null; i++) {
				final LocalDate date = scored.get(i);
				final int day = dates.indexOf(date);
				// No sunset or sunrise at all during polar day or night, which leaves nothing to score.
				final Number sunset = day < 0 ? null : sunsets.get(day);
				if (sunset == null || sunset.longValue() == 0) {
					continue;
				}
				final List<WeatherSeries> pathSeries = path.subList(i * pathPoints, (i + 1) * pathPoints)
								.stream()
								.map(point -> WeatherSeries.of(point, model))
								.toList();

				sunsetScorer.score(event, date, sunset.longValue(), SunsetGeometry.azimuth(event, cell.lat(), date), local, pathSeries, aerosols)
								.ifPresent(days::add);
			}
			models.add(new SunsetModelForecast(model, days));
		}
		return models;
	}

	/**
	 * Lookups of the weather cached from Open-Meteo, by whether it was there and fresh. Each
	 * one is a cell for a single point's forecast, or a lattice point for the map.
	 */
	static void countCache(final MeterRegistry meterRegistry, final String cache, final String result, final int count) {
		meterRegistry.counter("basecamp.sunset.weather.cache", "cache", cache, "result", result).increment(count);
	}

	private Optional<SunsetWeatherEntity> cached(final SunsetCellId cell) {
		final Instant oldestFresh = Instant.now().minus(sunsetProperties.getCacheTtl());
		return sunsetWeatherRepository.findById(cell)
						.filter(weather -> weather.getFetchedAt().isAfter(oldestFresh))
						.filter(weather -> weather.getModels().equals(modelsKey()));
	}

	private SunsetWeatherEntity fetch(final SunsetCellId cell) {
		final List<String> models = sunsetProperties.getModels();
		log.info("{} weather not in cache for cell {},{} - fetching from Open-Meteo", cell.getEvent(), cell.lat(), cell.lon());

		final Map<String, Object> forecast;
		final List<Map<String, Object>> path;
		try {
			forecast = openMeteoApiClient.getForecast(cell.lat(), cell.lon(), models, FORECAST_DAYS, cell.getEvent().variable());

			// These come back on UTC days rather than the cell's local ones, so they are asked
			// for one day more to be sure of covering the last local day.
			path = openMeteoApiClient.getCloud(pathPoints(cell, dates(forecast)), models, FORECAST_DAYS + 1);
		} catch (final RestClientException e) {
			log.error("Failed to fetch sunset weather for cell {},{}", cell.lat(), cell.lon(), e);
			throw new ResponseStatusException(BAD_GATEWAY, "Weather forecast unavailable", e);
		}

		final SunsetWeatherEntity weather = SunsetWeatherEntity.builder()
						.id(cell)
						.fetchedAt(Instant.now())
						.models(modelsKey())
						.forecast(forecast)
						.path(path)
						.aerosols(fetchAerosols(cell))
						.build();
		try {
			return sunsetWeatherRepository.save(weather);
		} catch (final DataIntegrityViolationException e) {
			// Two requests for a cell nobody had asked about before, both inserting it. The
			// other one's row is as good as this one's, and this request can answer without it.
			log.debug("Sunset weather for cell {},{} was cached concurrently", cell.lat(), cell.lon());
			return weather;
		}
	}

	/**
	 * A past day's weather. The local weather takes in the day either side, for the hours
	 * before an early sunrise and after a late sunset. The path and the aerosols come on UTC
	 * days, and a local day can reach into the UTC day either side of it, so those do too.
	 */
	private SunsetHistoryEntity fetchPast(final SunsetHistoryId id, final SunsetCellId cell) {
		final List<String> models = sunsetProperties.getModels();
		final LocalDate date = id.getDate();
		log.info("{} weather for {} not in cache for cell {},{} - fetching from Open-Meteo", cell.getEvent(), date,
						cell.lat(), cell.lon());

		final Map<String, Object> forecast;
		final List<Map<String, Object>> path;
		try {
			forecast = openMeteoApiClient.getPastForecast(cell.lat(), cell.lon(), models, date.minusDays(1), date.plusDays(1),
							cell.getEvent().variable());
			path = openMeteoApiClient.getPastCloud(pathPoints(cell, List.of(date)), models, date.minusDays(1), date.plusDays(1));
		} catch (final RestClientException e) {
			log.error("Failed to fetch past sunset weather for cell {},{} on {}", cell.lat(), cell.lon(), date, e);
			throw new ResponseStatusException(BAD_GATEWAY, "Weather history unavailable", e);
		}

		Map<String, Object> aerosols = null;
		try {
			aerosols = openMeteoApiClient.getPastAerosols(cell.lat(), cell.lon(), date.minusDays(1), date.plusDays(1));
		} catch (final RestClientException e) {
			log.warn("Failed to fetch past aerosols for cell {},{} on {} - scoring without them", cell.lat(), cell.lon(), date, e);
		}

		final SunsetHistoryEntity weather = SunsetHistoryEntity.builder()
						.id(id)
						.fetchedAt(Instant.now())
						.models(modelsKey())
						.forecast(forecast)
						.path(path)
						.aerosols(aerosols)
						.build();
		try {
			return sunsetHistoryRepository.save(weather);
		} catch (final DataIntegrityViolationException e) {
			log.debug("Past sunset weather for cell {},{} on {} was cached concurrently", cell.lat(), cell.lon(), date);
			return weather;
		}
	}

	/**
	 * The points along each day's bearing toward the sun, days in order and nearest first. They
	 * all go in the one request; the bearing moves a little from day to day, so each day gets its own.
	 */
	private static List<double[]> pathPoints(final SunsetCellId cell, final List<LocalDate> dates) {
		final List<double[]> points = new ArrayList<>();
		for (final LocalDate date : dates) {
			final double azimuth = SunsetGeometry.azimuth(cell.getEvent(), cell.lat(), date);
			for (final int km : SunsetScorer.PATH_POINTS_KM) {
				points.add(SunsetGeometry.destination(cell.lat(), cell.lon(), azimuth, km));
			}
		}
		return points;
	}

	/**
	 * The cell's offset from UTC on the given day. Open-Meteo gives every response the offset
	 * in force today, which for a day before a change of the clocks is not the one its own
	 * clocks showed, so it is worked out again from the time zone where that is known.
	 */
	static int offsetOn(final Map<String, Object> forecast, final LocalDate date) {
		final int today = ((Number) forecast.get("utc_offset_seconds")).intValue();
		if (!(forecast.get("timezone") instanceof String timezone)) {
			return today;
		}
		try {
			return ZoneId.of(timezone).getRules().getOffset(date.atTime(LocalTime.NOON)).getTotalSeconds();
		} catch (final DateTimeException e) {
			return today;
		}
	}

	/** Aerosols only refine the clarity factor, so the forecast goes ahead without them. */
	private Map<String, Object> fetchAerosols(final SunsetCellId cell) {
		try {
			return openMeteoApiClient.getAerosols(cell.lat(), cell.lon(), Math.min(FORECAST_DAYS + 1, AIR_QUALITY_MAX_DAYS));
		} catch (final RestClientException e) {
			log.warn("Failed to fetch aerosols for cell {},{} - scoring without them", cell.lat(), cell.lon(), e);
			return null;
		}
	}

	private String modelsKey() {
		return String.join(",", sunsetProperties.getModels());
	}

	/**
	 * The forecast's days as local dates. Open-Meteo gives each as the unix time of its local
	 * midnight, so shifting by the offset and reading the result as UTC recovers the date.
	 */
	@SuppressWarnings("unchecked")
	static List<LocalDate> dates(final Map<String, Object> forecast) {
		final int utcOffsetSeconds = ((Number) forecast.get("utc_offset_seconds")).intValue();
		final List<Number> midnights = (List<Number>) ((Map<String, Object>) forecast.get("daily")).get("time");
		return midnights.stream()
						.map(midnight -> Instant.ofEpochSecond(midnight.longValue() + utcOffsetSeconds).atOffset(ZoneOffset.UTC).toLocalDate())
						.toList();
	}

	/**
	 * When the sun sets or rises on each of the forecast's days, or null when the forecast was
	 * not asked for that. Suffixed with the model when several were asked for and bare for one,
	 * like the hourly variables.
	 */
	@SuppressWarnings("unchecked")
	static List<Number> times(final Map<String, Object> forecast, final SunEvent event, final String model) {
		final Map<String, Object> daily = (Map<String, Object>) forecast.get("daily");
		final Object perModel = daily.get(event.variable() + "_" + model);
		return (List<Number>) (perModel != null ? perModel : daily.get(event.variable()));
	}
}
