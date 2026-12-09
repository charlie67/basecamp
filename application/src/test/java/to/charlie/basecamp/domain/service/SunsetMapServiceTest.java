package to.charlie.basecamp.domain.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.configuration.SunsetProperties;
import to.charlie.basecamp.domain.model.SunEvent;
import to.charlie.basecamp.domain.model.dto.sunset.SunsetMapDay;
import to.charlie.basecamp.domain.model.dto.sunset.SunsetMapResponse;
import to.charlie.basecamp.domain.model.entity.SunsetMapHistoryEntity;
import to.charlie.basecamp.domain.model.entity.SunsetMapHistoryId;
import to.charlie.basecamp.domain.model.entity.SunsetMapPointId;
import to.charlie.basecamp.domain.model.entity.SunsetMapWeatherEntity;
import to.charlie.basecamp.infrastructure.dal.repository.SunsetMapHistoryRepository;
import to.charlie.basecamp.infrastructure.dal.repository.SunsetMapWeatherRepository;
import to.charlie.basecamp.infrastructure.rest.client.OpenMeteoApiClient;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.ToDoubleFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SunsetMapServiceTest {

	private static final String MODEL = "ukmo_seamless";
	private static final long HOUR = 3600;
	private static final long MIDNIGHT = LocalDate.now(ZoneOffset.UTC).atStartOfDay().toEpochSecond(ZoneOffset.UTC);
	// A summer's day, asked about once the clocks have gone back, and the midnight its weather starts at.
	private static final LocalDate PAST = LocalDate.of(2025, 6, 10);
	private static final long PAST_FIRST_MIDNIGHT = PAST.minusDays(1).atStartOfDay().toEpochSecond(ZoneOffset.UTC);

	private final OpenMeteoApiClient client = mock(OpenMeteoApiClient.class);
	private final SunsetMapWeatherRepository repository = mock(SunsetMapWeatherRepository.class);
	private final SunsetMapHistoryRepository historyRepository = mock(SunsetMapHistoryRepository.class);
	private final SunsetProperties properties = new SunsetProperties();
	private final SunsetMapService service = new SunsetMapService(client, repository, historyRepository, new SunsetScorer(), properties, new SimpleMeterRegistry());

	// What the repository holds, and every point Open-Meteo has been asked for.
	private final Map<SunsetMapPointId, SunsetMapWeatherEntity> cache = new HashMap<>();
	private final List<double[]> asked = new ArrayList<>();
	private final Map<SunsetMapHistoryId, SunsetMapHistoryEntity> historyCache = new HashMap<>();
	private final List<double[]> askedPast = new ArrayList<>();
	// Low cloud at a point, by its longitude. Clear everywhere unless a test says otherwise.
	private ToDoubleFunction<Double> lowCloudAtLon = lon -> 0;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		when(repository.findAllById(any())).thenAnswer(call -> {
			final List<SunsetMapWeatherEntity> found = new ArrayList<>();
			((Iterable<SunsetMapPointId>) call.getArgument(0)).forEach(id -> found.add(cache.get(id)));
			return found.stream().filter(Objects::nonNull).toList();
		});
		when(repository.saveAll(anyList())).thenAnswer(call -> {
			final List<SunsetMapWeatherEntity> saved = call.getArgument(0);
			saved.forEach(entity -> cache.put(entity.getId(), entity));
			return saved;
		});
		when(client.getForecasts(anyList(), eq(MODEL), anyInt())).thenAnswer(call -> {
			final List<double[]> points = call.getArgument(0);
			asked.addAll(points);
			return points.stream().map(point -> forecast(lowCloudAtLon.applyAsDouble(point[1]), MIDNIGHT, null)).toList();
		});
		when(historyRepository.findAllById(any())).thenAnswer(call -> {
			final List<SunsetMapHistoryEntity> found = new ArrayList<>();
			((Iterable<SunsetMapHistoryId>) call.getArgument(0)).forEach(id -> found.add(historyCache.get(id)));
			return found.stream().filter(Objects::nonNull).toList();
		});
		when(historyRepository.saveAll(anyList())).thenAnswer(call -> {
			final List<SunsetMapHistoryEntity> saved = call.getArgument(0);
			saved.forEach(entity -> historyCache.put(entity.getId(), entity));
			return saved;
		});
		when(client.getPastForecasts(anyList(), eq(MODEL), eq(PAST.minusDays(1)), eq(PAST.plusDays(1)))).thenAnswer(call -> {
			final List<double[]> points = call.getArgument(0);
			askedPast.addAll(points);
			return points.stream()
							.map(point -> forecast(lowCloudAtLon.applyAsDouble(point[1]), PAST_FIRST_MIDNIGHT, "Europe/London"))
							.toList();
		});
	}

	@Test
	void scoresEveryPointOfALatticeThatReachesTheEdgesOfTheArea() {
		final SunsetMapResponse map = service.getMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3);

		// Tenth-of-a-degree rows, and columns twice as far apart.
		assertThat(map.south()).isEqualTo(51.0);
		assertThat(map.west()).isEqualTo(-3.0);
		assertThat(map.latStep()).isEqualTo(0.1);
		assertThat(map.lonStep()).isEqualTo(0.2);
		assertThat(map.rows()).isEqualTo(5);
		assertThat(map.cols()).isEqualTo(5);
		assertThat(map.model()).isEqualTo(MODEL);

		assertThat(map.days()).hasSize(3);
		assertThat(map.days().getFirst().date()).isEqualTo(LocalDate.now(ZoneOffset.UTC));
		assertThat(map.days().getFirst().time()).isEqualTo(MIDNIGHT + 16 * HOUR + HOUR / 2);
		assertThat(map.days()).allSatisfy(day ->
						assertThat(day.scores()).hasSize(25).allSatisfy(score -> assertThat(score).isGreaterThan(9.5)));
	}

	@Test
	void cloudBeyondTheAreaTowardTheSunLowersTheScores() {
		// Overcast well to the west: nothing over the area itself, but across the far end of
		// every path the light arrives by.
		lowCloudAtLon = lon -> lon <= -5 ? 100 : 0;

		final SunsetMapResponse map = service.getMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3);

		assertThat(map.days().getFirst().scores()).allSatisfy(score -> assertThat(score).isBetween(1.0, 9.0));
		assertThat(asked).anySatisfy(point -> assertThat(point[1]).isLessThanOrEqualTo(-5));
	}

	@Test
	void theSunriseIsLitFromTheEastSoCloudToTheWestDoesNotTouchIt() {
		lowCloudAtLon = lon -> lon <= -5 ? 100 : 0;

		final SunsetMapResponse sunrise = service.getMap(SunEvent.SUNRISE, 51.03, -2.95, 51.38, -2.3);

		assertThat(sunrise.days().getFirst().time()).isEqualTo(MIDNIGHT + 7 * HOUR + HOUR / 2);
		assertThat(sunrise.days().getFirst().scores()).allSatisfy(score -> assertThat(score).isGreaterThan(9.5));
		assertThat(asked).allSatisfy(point -> assertThat(point[1]).isGreaterThan(-5));
	}

	@Test
	void cloudToTheEastLowersTheSunriseAndLeavesTheSunsetAlone() {
		// From just east of the area on. The sunrise bears anywhere from about 50 to 130 degrees
		// over a year at this latitude, so its far path points land past here in every season;
		// cloud only from the meridian on missed most of them around midwinter, when the sun
		// rises well to the south-east. The sunset paths all head west, and the lattice they are
		// read from never reaches further east than 2 degrees west.
		lowCloudAtLon = lon -> lon >= -1.5 ? 100 : 0;

		final SunsetMapResponse sunrise = service.getMap(SunEvent.SUNRISE, 51.03, -2.95, 51.38, -2.3);
		final SunsetMapResponse sunset = service.getMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3);

		assertThat(sunrise.days().getFirst().scores()).allSatisfy(score -> assertThat(score).isBetween(1.0, 9.0));
		assertThat(sunset.days().getFirst().scores()).allSatisfy(score -> assertThat(score).isGreaterThan(9.5));
	}

	@Test
	void theSunriseOverAnAreaReusesTheWeatherFetchedForItsSunset() {
		service.getMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3);
		final int fetched = asked.size();

		service.getMap(SunEvent.SUNRISE, 51.03, -2.95, 51.38, -2.3);

		// Only the points its paths cross to the east: the area's own are already there.
		assertThat(asked.subList(fetched, asked.size())).isNotEmpty().allSatisfy(point -> assertThat(point[1]).isGreaterThan(-2.3));
	}

	@Test
	void aSecondLookAtTheSameAreaIsAnsweredFromTheCache() {
		service.getMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3);
		final int fetched = asked.size();

		final SunsetMapResponse again = service.getMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3);

		assertThat(asked).hasSize(fetched);
		assertThat(again.days()).hasSize(3);
	}

	@Test
	void weatherOlderThanTheCacheAllowsIsFetchedAgain() {
		service.getMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3);
		final int fetched = asked.size();
		cache.values().forEach(entity -> entity.setFetchedAt(Instant.now().minus(properties.getMapCacheTtl()).minus(Duration.ofMinutes(1))));

		service.getMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3);

		assertThat(asked).hasSize(2 * fetched);
	}

	@Test
	void aWiderAreaIsScoredOnACoarserLatticeToStayUnderThePointLimit() {
		final SunsetMapResponse britain = service.getMap(SunEvent.SUNSET, 49.5, -11, 61, 3);

		assertThat(britain.latStep()).isEqualTo(1.0);
		assertThat(britain.lonStep()).isEqualTo(2.0);
		assertThat(britain.rows() * britain.cols()).isLessThanOrEqualTo(properties.getMapMaxPoints());
		assertThat(britain.days().getFirst().scores()).hasSize(britain.rows() * britain.cols());
	}

	@Test
	void anAreaTooWideForEvenTheCoarsestLatticeIsRefusedWithoutFetchingAnything() {
		assertThatThrownBy(() -> service.getMap(SunEvent.SUNSET, -90, -180, 90, 180))
						.isInstanceOfSatisfying(ResponseStatusException.class,
										e -> assertThat(e.getStatusCode()).isEqualTo(SunsetMapService.AREA_TOO_LARGE));
		verify(client, never()).getForecasts(anyList(), any(), anyInt());
	}

	@Test
	void aPastDayIsScoredOnItsOwnFromItsOwnWeather() {
		final SunsetMapResponse map = service.getPastMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3, PAST);

		assertThat(map.days()).hasSize(1);
		final SunsetMapDay day = map.days().getFirst();
		assertThat(day.date()).isEqualTo(PAST);
		assertThat(day.time()).isEqualTo(PAST_FIRST_MIDNIGHT + 24 * HOUR + 16 * HOUR + HOUR / 2);
		// Open-Meteo gives today's GMT, but London was on BST that day.
		assertThat(day.utcOffsetSeconds()).isEqualTo(3600);
		assertThat(day.scores()).hasSize(25).allSatisfy(score -> assertThat(score).isGreaterThan(9.5));
		assertThat(askedPast).isNotEmpty();
		verify(client, never()).getForecasts(anyList(), any(), anyInt());
	}

	@Test
	void aPastDayIsKeptForGood() {
		service.getPastMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3, PAST);
		final int fetched = askedPast.size();
		historyCache.values().forEach(entity -> entity.setFetchedAt(Instant.now().minus(Duration.ofDays(365))));

		final SunsetMapResponse again = service.getPastMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3, PAST);

		assertThat(askedPast).hasSize(fetched);
		assertThat(again.days()).hasSize(1);
	}

	@Test
	void aPastDayIsCachedApartFromTheForecast() {
		service.getMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3);
		final int forecastRows = cache.size();

		service.getPastMap(SunEvent.SUNSET, 51.03, -2.95, 51.38, -2.3, PAST);

		// Every one of the area's 25 points is fetched for the day, though the forecast has them all.
		assertThat(askedPast.stream().filter(point -> point[0] >= 51 && point[0] <= 51.4 && point[1] >= -3 && point[1] <= -2.2))
						.hasSize(25);
		assertThat(cache).hasSize(forecastRows);
		assertThat(historyCache).hasSize(askedPast.size());
	}

	/**
	 * Three days of a fine evening sky from the given midnight, in the shape Open-Meteo answers
	 * with for a single model, with its time zone where one is given.
	 */
	private static Map<String, Object> forecast(final double low, final long midnight, final String timezone) {
		final List<Number> times = new ArrayList<>();
		for (int hour = 0; hour < 72; hour++) {
			times.add(midnight + hour * HOUR);
		}
		final Map<String, Object> hourly = new HashMap<>();
		hourly.put("time", times);
		hourly.put("cloud_cover_high", constant(50));
		hourly.put("cloud_cover_mid", constant(10));
		hourly.put("cloud_cover_low", constant(low));
		hourly.put("relative_humidity_2m", constant(50));
		hourly.put("visibility", constant(30_000));
		hourly.put("precipitation", constant(0));
		hourly.put("pressure_msl", constant(1010));

		final List<Number> days = new ArrayList<>();
		final List<Number> sunsets = new ArrayList<>();
		final List<Number> sunrises = new ArrayList<>();
		for (int day = 0; day < 3; day++) {
			days.add(midnight + day * 24 * HOUR);
			sunsets.add(midnight + day * 24 * HOUR + 16 * HOUR + HOUR / 2);
			sunrises.add(midnight + day * 24 * HOUR + 7 * HOUR + HOUR / 2);
		}
		final Map<String, Object> forecast = new HashMap<>(Map.of("utc_offset_seconds", 0, "hourly", hourly,
						"daily", Map.of("time", days, "sunset", sunsets, "sunrise", sunrises)));
		if (timezone != null) {
			forecast.put("timezone", timezone);
		}
		return forecast;
	}

	private static List<Number> constant(final double value) {
		return Collections.nCopies(72, value);
	}
}
