package to.charlie.basecamp.domain.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.configuration.SummitProperties;
import to.charlie.basecamp.domain.model.dto.summit.SummitWeather;
import to.charlie.basecamp.domain.model.dto.summit.SummitWeatherResponse;
import to.charlie.basecamp.domain.model.entity.SummitEntity;
import to.charlie.basecamp.domain.model.entity.SummitWeatherEntity;
import to.charlie.basecamp.domain.model.entity.SunsetMapPointId;
import to.charlie.basecamp.infrastructure.dal.repository.SummitWeatherRepository;
import to.charlie.basecamp.infrastructure.rest.client.OpenMeteoApiClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import static org.springframework.http.HttpStatus.BAD_GATEWAY;
import static org.springframework.http.HttpStatus.TOO_MANY_REQUESTS;

/**
 * The summits in a view of the map, each with the weather at its own height, for the next few
 * days: how cold it is and how cold it feels, the wind, whether it is in the cloud, and whether
 * it is raining.
 *
 * <p>The weather is fetched by cell, a twentieth of a degree each way, rather than by summit:
 * neighbouring summits share it, and each is read off it at its own height by
 * {@link SummitProfile}. A cell's weather takes in the pressure levels around every summit in it
 * that has been shown, so a summit shown later that needs another level fetches the cell again.
 *
 * <p>Cached weather is served as it is for {@link SummitProperties#getWeatherCacheTtl()}, then
 * asked for again. Should that fail, the cached weather is shown anyway, marked stale, for as long
 * as it is younger than {@link SummitProperties#getWeatherFallbackMaxAge()}. Only with nothing
 * that young does the view fail.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SummitWeatherService {

	/** Cells are this many hundredths of a degree each way, about the Met Office UK model's 2km grid twice over. */
	static final int CELL_HUNDREDTHS = 5;

	/** Each cell asks for several dozen variables, so fewer to a request than the sunset map's. */
	private static final int CELLS_PER_REQUEST = 50;

	private static final long HOUR_SECONDS = 3600;

	private final SummitService summitService;
	private final OpenMeteoApiClient openMeteoApiClient;
	private final SummitWeatherRepository summitWeatherRepository;
	private final SummitProperties properties;

	// One fetch at a time, so two overlapping views do not both pay for the cells they share.
	private final Lock fetchLock = new ReentrantLock();

	private record Weather(Instant fetchedAt, Map<String, Object> forecast) {}

	/** The weather for the cells that have any, and whether any of it is the stale fallback. */
	private record Loaded(Map<SunsetMapPointId, Weather> weather, boolean stale) {}

	public SummitWeatherResponse getMap(final double south, final double west, final double north, final double east) {
		final String model = properties.getModel();
		final List<SummitEntity> summits = summitService.inView(south, west, north, east);
		if (summits.isEmpty()) {
			return new SummitWeatherResponse(model, null, 0, List.of(), false, 0, List.of());
		}

		final Map<SunsetMapPointId, Set<Integer>> levels = new LinkedHashMap<>();
		summits.forEach(summit -> levels.computeIfAbsent(cell(summit), id -> new TreeSet<>(Comparator.reverseOrder()))
						.addAll(SummitProfile.levelsAround(summit.getElevation())));
		final Loaded loaded = load(levels, model);
		final Map<SunsetMapPointId, Weather> weather = loaded.weather();
		// Where fetching failed, a cell with nothing cached young enough has no weather to show.
		final List<SummitEntity> withWeather = summits.stream().filter(summit -> weather.containsKey(cell(summit))).toList();

		// The summit nearest the middle of the view stands for all of it when saying which hours
		// there are and what the clocks there say.
		final double middleLat = (south + north) / 2;
		final double middleLon = (west + east) / 2;
		final SummitEntity middle = withWeather.stream()
						.min(Comparator.comparingDouble(summit -> Math.hypot(summit.getLat() - middleLat, summit.getLon() - middleLon)))
						.orElseThrow();
		final Map<String, Object> middleForecast = weather.get(cell(middle)).forecast();
		final long currentHour = Instant.now().getEpochSecond() / HOUR_SECONDS * HOUR_SECONDS;
		final List<Long> times = SummitProfile.at(middleForecast, model, middle.getElevation()).times().stream()
						.filter(time -> time >= currentHour)
						.toList();
		final int utcOffsetSeconds = middleForecast.get("utc_offset_seconds") instanceof Number offset ? offset.intValue() : 0;

		// Every summit, those without weather included, so the map keeps showing them.
		final List<SummitWeather> shown = summits.stream()
						.map(summit -> weather.containsKey(cell(summit))
										? summitWeather(summit, weather.get(cell(summit)).forecast(), model, times)
										: withoutWeather(summit))
						.toList();
		final Instant oldest = weather.values().stream().map(Weather::fetchedAt).min(Instant::compareTo).orElseThrow();
		return new SummitWeatherResponse(model, oldest, utcOffsetSeconds, times, loaded.stale(),
						summits.size() - withWeather.size(), shown);
	}

	private SummitWeather summitWeather(final SummitEntity summit, final Map<String, Object> forecast,
	                                    final String model, final List<Long> times) {
		final SummitProfile.CloudRules rules = new SummitProfile.CloudRules(
						properties.getFineModelArea().contains(summit.getLat(), summit.getLon())
										? properties.getFineCloudHumidity() : properties.getCoarseCloudHumidity(),
						properties.getRainCloudMm(), properties.getRainCloudHumidity());
		final SummitProfile.Series series = SummitProfile.at(forecast, model, summit.getElevation(), rules);
		// Every cell is asked for the same days, but each starts at its own midnight, so the
		// hours are lined up by time rather than by position.
		final Map<Long, Integer> index = new HashMap<>();
		for (int i = 0; i < series.times().size(); i++) {
			index.put(series.times().get(i), i);
		}
		final Function<List<Double>, List<Double>> aligned = values -> times.stream()
						.map(index::get)
						.map(i -> i == null ? null : values.get(i))
						.toList();
		final List<SummitProfile.Cloud> cloud = times.stream()
						.map(index::get)
						.map(i -> i == null ? null : series.cloud().get(i))
						.toList();
		final Function<Function<SummitProfile.Cloud, Double>, List<Double>> cloudHeight = height -> cloud.stream()
						.map(each -> each == null ? null : height.apply(each))
						.map(metres -> metres == null ? null : Math.round(metres / 10.0) * 10.0)
						.toList();

		final List<Double> temperature = aligned.apply(series.temperature());
		final List<Double> windSpeed = aligned.apply(series.windSpeed());
		final List<Double> feelsLike = new ArrayList<>(times.size());
		for (int i = 0; i < times.size(); i++) {
			feelsLike.add(SummitProfile.feelsLike(temperature.get(i), windSpeed.get(i)));
		}
		return new SummitWeather(
						summit.getOsmId(), summit.getName(), summit.getLat(), summit.getLon(),
						Math.round(summit.getElevation()), summit.isElevationEstimated(),
						round(temperature, 10), round(feelsLike, 10), round(windSpeed, 10),
						round(aligned.apply(series.humidity()), 1), round(aligned.apply(series.precipitation()), 10),
						cloud.stream().map(each -> each == null ? null : each.inCloud()).toList(),
						cloudHeight.apply(SummitProfile.Cloud::base),
						cloud.stream().map(each -> each == null ? null : each.baseLower()).toList(),
						cloudHeight.apply(SummitProfile.Cloud::topBelow),
						cloudHeight.apply(SummitProfile.Cloud::checkedTo),
						cloud.stream().map(each -> each == null ? null : each.fromRain()).toList(),
						forecast.get("elevation") instanceof Number ground ? ground.doubleValue() : null);
	}

	/** A summit with nothing to say about its weather: every list empty. */
	private static SummitWeather withoutWeather(final SummitEntity summit) {
		return new SummitWeather(
						summit.getOsmId(), summit.getName(), summit.getLat(), summit.getLon(),
						Math.round(summit.getElevation()), summit.isElevationEstimated(),
						List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
						List.of(), null);
	}

	/**
	 * The weather for the cells, with at least the levels given for each, fetching what the cache
	 * has no fresh weather for. Where fetching fails, a cell falls back to what the cache has if
	 * it is young enough, and is left out otherwise; only with nothing at all to show does this fail.
	 */
	private Loaded load(final Map<SunsetMapPointId, Set<Integer>> levels, final String model) {
		fetchLock.lock();
		try {
			final Instant now = Instant.now();
			final Instant oldestFresh = now.minus(properties.getWeatherCacheTtl());
			final Instant oldestUsable = now.minus(properties.getWeatherFallbackMaxAge());
			final Map<SunsetMapPointId, Weather> weather = new HashMap<>();
			final Map<SunsetMapPointId, Weather> fallback = new HashMap<>();
			summitWeatherRepository.findAllById(levels.keySet()).stream()
							.filter(cached -> cached.getModel().equals(model))
							.filter(cached -> cached.getFetchedAt().isAfter(oldestUsable))
							.filter(cached -> SummitProfile.hasLevels(cached.getForecast(), model, levels.get(cached.getId())))
							.forEach(cached -> (cached.getFetchedAt().isAfter(oldestFresh) ? weather : fallback)
											.put(cached.getId(), new Weather(cached.getFetchedAt(), cached.getForecast())));

			final List<SunsetMapPointId> missing = levels.keySet().stream().filter(id -> !weather.containsKey(id)).toList();
			if (missing.isEmpty()) {
				return new Loaded(weather, false);
			}
			log.info("Summit weather not fresh in cache for {} of {} cells - fetching from Open-Meteo", missing.size(), levels.size());

			final List<SummitWeatherEntity> fetched = new ArrayList<>();
			ResponseStatusException failure = null;
			try {
				fetch(missing, levels, model, fetched);
			} catch (final HttpClientErrorException.TooManyRequests e) {
				log.warn("Open-Meteo rate limit reached fetching summit weather for {} cells", missing.size());
				failure = new ResponseStatusException(TOO_MANY_REQUESTS, "Weather forecast rate limit reached", e);
			} catch (final RestClientException e) {
				log.error("Failed to fetch summit weather for {} cells", missing.size(), e);
				failure = new ResponseStatusException(BAD_GATEWAY, "Weather forecast unavailable", e);
			} finally {
				// Kept even when a later request failed, so that trying again only asks for the rest.
				save(fetched);
			}
			fetched.forEach(entity -> weather.put(entity.getId(), new Weather(entity.getFetchedAt(), entity.getForecast())));
			if (failure == null) {
				return new Loaded(weather, false);
			}

			boolean stale = false;
			for (final SunsetMapPointId id : missing) {
				if (!weather.containsKey(id) && fallback.containsKey(id)) {
					weather.put(id, fallback.get(id));
					stale = true;
				}
			}
			if (weather.isEmpty()) {
				throw failure;
			}
			log.warn("Showing summit weather for {} of {} cells from the cache, up to {} old, as fetching it failed",
							levels.size() - (int) missing.stream().filter(id -> !weather.containsKey(id)).count(), levels.size(),
							properties.getWeatherFallbackMaxAge());
			return new Loaded(weather, stale);
		} finally {
			fetchLock.unlock();
		}
	}

	/** Fetches the cells' weather into {@code fetched}, a request at a time, stopping at the first that fails. */
	private void fetch(final List<SunsetMapPointId> cells, final Map<SunsetMapPointId, Set<Integer>> levels,
	                   final String model, final List<SummitWeatherEntity> fetched) {
		for (int from = 0; from < cells.size(); from += CELLS_PER_REQUEST) {
			final List<SunsetMapPointId> batch = cells.subList(from, Math.min(from + CELLS_PER_REQUEST, cells.size()));
			// One request asks every cell for the same levels: all those any of them needs.
			final Set<Integer> batchLevels = new TreeSet<>(Comparator.reverseOrder());
			batch.forEach(id -> batchLevels.addAll(levels.get(id)));
			final List<Map<String, Object>> forecasts = openMeteoApiClient.getProfiles(
							batch.stream().map(id -> new double[]{id.lat(), id.lon()}).toList(),
							model, List.copyOf(batchLevels), properties.getForecastDays());
			if (forecasts.size() != batch.size()) {
				throw new RestClientException("Open-Meteo answered for " + forecasts.size() + " of " + batch.size() + " cells");
			}
			final Instant now = Instant.now();
			for (int i = 0; i < batch.size(); i++) {
				fetched.add(SummitWeatherEntity.builder()
								.id(batch.get(i)).fetchedAt(now).model(model).forecast(forecasts.get(i))
								.build());
			}
		}
	}

	private void save(final List<SummitWeatherEntity> fetched) {
		if (fetched.isEmpty()) {
			return;
		}
		try {
			summitWeatherRepository.saveAll(fetched);
		} catch (final DataIntegrityViolationException e) {
			// Another instance cached some of the same cells first. Its rows are as good as these.
			log.debug("Summit weather was cached concurrently", e);
		}
	}

	/** The cell a summit's weather is fetched for: the nearest point of the cell lattice. */
	static SunsetMapPointId cell(final SummitEntity summit) {
		return SunsetMapPointId.of(
						(int) Math.round(summit.getLat() * 100 / CELL_HUNDREDTHS) * CELL_HUNDREDTHS,
						(int) Math.round(summit.getLon() * 100 / CELL_HUNDREDTHS) * CELL_HUNDREDTHS);
	}

	private static List<Double> round(final List<Double> values, final int per) {
		return values.stream().map(value -> value == null ? null : Math.round(value * per) / (double) per).toList();
	}
}
