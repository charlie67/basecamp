package to.charlie.basecamp.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.configuration.SummitProperties;
import to.charlie.basecamp.domain.model.dto.summit.SummitWeather;
import to.charlie.basecamp.domain.model.dto.summit.SummitWeatherResponse;
import to.charlie.basecamp.domain.model.entity.SummitEntity;
import to.charlie.basecamp.domain.model.entity.SummitWeatherEntity;
import to.charlie.basecamp.domain.model.entity.SunsetMapPointId;
import to.charlie.basecamp.infrastructure.dal.repository.SummitWeatherRepository;
import to.charlie.basecamp.infrastructure.rest.client.OpenMeteoApiClient;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SummitWeatherServiceTest {

	private static final String MODEL = "ukmo_seamless";
	private static final long HOUR = 3600;
	private static final long MIDNIGHT = LocalDate.now(ZoneOffset.UTC).atStartOfDay().toEpochSecond(ZoneOffset.UTC);

	private final SummitService summitService = mock(SummitService.class);
	private final OpenMeteoApiClient client = mock(OpenMeteoApiClient.class);
	private final SummitWeatherRepository repository = mock(SummitWeatherRepository.class);
	private final SummitProperties properties = new SummitProperties();
	private final SummitWeatherService service = new SummitWeatherService(summitService, client, repository, properties);

	private final Map<SunsetMapPointId, SummitWeatherEntity> cache = new HashMap<>();
	// Every point Open-Meteo has been asked for, and the levels each request asked for.
	private final List<double[]> asked = new ArrayList<>();
	private final List<List<Integer>> askedLevels = new ArrayList<>();

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		when(repository.findAllById(any())).thenAnswer(call -> {
			final List<SummitWeatherEntity> found = new ArrayList<>();
			((Iterable<SunsetMapPointId>) call.getArgument(0)).forEach(id -> found.add(cache.get(id)));
			return found.stream().filter(Objects::nonNull).toList();
		});
		when(repository.saveAll(anyList())).thenAnswer(call -> {
			final List<SummitWeatherEntity> saved = call.getArgument(0);
			saved.forEach(entity -> cache.put(entity.getId(), entity));
			return saved;
		});
		when(client.getProfiles(anyList(), eq(MODEL), anyList(), anyInt())).thenAnswer(call -> {
			final List<double[]> points = call.getArgument(0);
			final List<Integer> levels = call.getArgument(2);
			asked.addAll(points);
			askedLevels.add(levels);
			return points.stream().map(point -> forecast(levels)).toList();
		});
	}

	@Test
	void getMap_whenSummitsInView_thenEachHasTheWeatherAtItsOwnHeightFromTheCurrentHour() {
		inView(summit(1, 53.0685, -4.0763, "Snowdon", 1085.0));

		final SummitWeatherResponse map = service.getMap(53.0, -4.2, 53.1, -4.0);

		final long currentHour = Instant.now().getEpochSecond() / HOUR * HOUR;
		assertThat(map.model()).isEqualTo(MODEL);
		assertThat(map.times().getFirst()).isEqualTo(currentHour);
		assertThat(map.times().getLast()).isEqualTo(MIDNIGHT + 95 * HOUR);
		assertThat(askedLevels).containsExactly(List.of(950, 925, 900, 850));
		// Fetched for the cell around it rather than the summit itself.
		assertThat(asked).singleElement().satisfies(point -> assertThat(point).containsExactly(53.05, -4.1));

		final SummitWeather snowdon = map.summits().getFirst();
		assertThat(snowdon.name()).isEqualTo("Snowdon");
		assertThat(snowdon.elevation()).isEqualTo(1085);
		assertThat(snowdon.temperature()).hasSameSizeAs(map.times());
		// 10°C at sea level, falling 6.5° a kilometre up the levels.
		assertThat(snowdon.temperature().getFirst()).isCloseTo(2.9, within(0.05));
		assertThat(snowdon.humidity().getFirst()).isEqualTo(100);
		assertThat(snowdon.windSpeed().getFirst()).isEqualTo(30);
		assertThat(snowdon.feelsLike().getFirst()).isLessThan(snowdon.temperature().getFirst());
		assertThat(snowdon.precipitation().getFirst()).isEqualTo(0.2);
	}

	@Test
	void getMap_whenTwoSummitsShareACell_thenItsWeatherIsFetchedOnce() {
		inView(summit(1, 54.4541, -3.2117, "Scafell Pike", 978.0), summit(2, 54.4405, -3.2250, "Scafell", 964.0));

		final SummitWeatherResponse map = service.getMap(54.4, -3.3, 54.5, -3.1);

		assertThat(asked).hasSize(1);
		assertThat(map.summits()).hasSize(2);
	}

	@Test
	void getMap_whenAskedAgain_thenAnsweredFromTheCache() {
		inView(summit(1, 53.0685, -4.0763, "Snowdon", 1085.0));

		service.getMap(53.0, -4.2, 53.1, -4.0);
		service.getMap(53.0, -4.2, 53.1, -4.0);

		assertThat(asked).hasSize(1);
	}

	@Test
	void getMap_whenTheCachedCellLacksALevelANewSummitNeeds_thenFetchedAgain() {
		inView(summit(1, 53.0685, -4.0763, "Low hill", 300.0));
		service.getMap(53.0, -4.2, 53.1, -4.0);

		inView(summit(1, 53.0685, -4.0763, "Low hill", 300.0), summit(2, 53.0700, -4.0800, "Higher hill", 1085.0));
		service.getMap(53.0, -4.2, 53.1, -4.0);

		assertThat(asked).hasSize(2);
		assertThat(askedLevels.getLast()).containsExactly(1000, 975, 950, 925, 900, 850);
	}

	@Test
	void getMap_whenNoSummits_thenEmptyWithoutAskingForWeather() {
		inView();

		final SummitWeatherResponse map = service.getMap(53.0, -4.2, 53.1, -4.0);

		assertThat(map.summits()).isEmpty();
		verify(client, never()).getProfiles(anyList(), any(), anyList(), anyInt());
	}

	@Test
	void getMap_whenRateLimited_thenTooManyRequests() {
		inView(summit(1, 53.0685, -4.0763, "Snowdon", 1085.0));
		when(client.getProfiles(anyList(), eq(MODEL), anyList(), anyInt())).thenThrow(
						HttpClientErrorException.create(HttpStatus.TOO_MANY_REQUESTS, "Too Many Requests", null, null, null));

		assertThatThrownBy(() -> service.getMap(53.0, -4.2, 53.1, -4.0))
						.isInstanceOfSatisfying(ResponseStatusException.class,
										e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
	}

	@Test
	void getMap_whenTheCacheIsOlderThanTwoHours_thenFetchedAfresh() {
		inView(summit(1, 53.0685, -4.0763, "Snowdon", 1085.0));
		cached(53.05, -4.1, Duration.ofHours(3));

		final SummitWeatherResponse map = service.getMap(53.0, -4.2, 53.1, -4.0);

		assertThat(asked).hasSize(1);
		assertThat(map.stale()).isFalse();
	}

	@Test
	void getMap_whenFetchingFailsButTheCacheIsUnderADayOld_thenTheCacheMarkedStale() {
		inView(summit(1, 53.0685, -4.0763, "Snowdon", 1085.0));
		final Instant fetchedAt = cached(53.05, -4.1, Duration.ofHours(5));
		when(client.getProfiles(anyList(), eq(MODEL), anyList(), anyInt())).thenThrow(new ResourceAccessException("timed out"));

		final SummitWeatherResponse map = service.getMap(53.0, -4.2, 53.1, -4.0);

		assertThat(map.stale()).isTrue();
		assertThat(map.fetchedAt()).isEqualTo(fetchedAt);
		assertThat(map.summits()).singleElement().satisfies(summit -> assertThat(summit.temperature().getFirst()).isNotNull());
	}

	@Test
	void getMap_whenFetchingFailsAndTheCacheIsOverADayOld_thenFails() {
		inView(summit(1, 53.0685, -4.0763, "Snowdon", 1085.0));
		cached(53.05, -4.1, Duration.ofHours(25));
		when(client.getProfiles(anyList(), eq(MODEL), anyList(), anyInt())).thenThrow(new ResourceAccessException("timed out"));

		assertThatThrownBy(() -> service.getMap(53.0, -4.2, 53.1, -4.0))
						.isInstanceOfSatisfying(ResponseStatusException.class,
										e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
	}

	@Test
	void getMap_whenFetchingFailsForACellWithNothingCached_thenItsSummitsHaveNoWeatherAndAreCounted() {
		inView(summit(1, 53.0685, -4.0763, "Snowdon", 1085.0), summit(2, 54.4541, -3.2117, "Scafell Pike", 978.0));
		cached(53.05, -4.1, Duration.ofHours(5));
		when(client.getProfiles(anyList(), eq(MODEL), anyList(), anyInt())).thenThrow(new ResourceAccessException("timed out"));

		final SummitWeatherResponse map = service.getMap(53.0, -4.2, 54.5, -3.1);

		assertThat(map.summits()).extracting(SummitWeather::name).containsExactly("Snowdon", "Scafell Pike");
		assertThat(map.summits().get(0).temperature()).isNotEmpty();
		assertThat(map.summits().get(1).temperature()).isEmpty();
		assertThat(map.unavailable()).isEqualTo(1);
		assertThat(map.stale()).isTrue();
	}

	/** Weather for a cell, as fetched the given while ago, with every level a summit could need. */
	private Instant cached(final double lat, final double lon, final Duration age) {
		final Instant fetchedAt = Instant.now().minus(age);
		final SunsetMapPointId id = SunsetMapPointId.of((int) Math.round(lat * 100), (int) Math.round(lon * 100));
		cache.put(id, SummitWeatherEntity.builder().id(id).fetchedAt(fetchedAt).model(MODEL)
						.forecast(forecast(List.copyOf(SummitProfile.LEVELS.keySet()))).build());
		return fetchedAt;
	}

	private void inView(final SummitEntity... summits) {
		when(summitService.inView(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(summits));
	}

	private static SummitEntity summit(final long id, final double lat, final double lon, final String name,
	                                   final Double elevation) {
		return SummitEntity.builder().osmId(id).lat(lat).lon(lon).name(name).elevation(elevation).build();
	}

	/**
	 * Four days from UTC midnight. The ground is at 400m; each level is at its standard height,
	 * 10°C at sea level and 6.5° colder a kilometre up, saturated above 900m with a 30km/h wind.
	 */
	private static Map<String, Object> forecast(final List<Integer> levels) {
		final int hours = 96;
		final Map<String, Object> hourly = new HashMap<>();
		hourly.put("time", LongStream.range(0, hours).mapToObj(hour -> MIDNIGHT + hour * HOUR).toList());
		hourly.put("temperature_2m", repeat(10 - 0.0065 * 400, hours));
		hourly.put("relative_humidity_2m", repeat(70, hours));
		hourly.put("wind_speed_10m", repeat(15, hours));
		hourly.put("precipitation", repeat(0.2, hours));
		for (final int level : levels) {
			final double height = SummitProfile.LEVELS.get(level);
			hourly.put("geopotential_height_" + level + "hPa", repeat(height, hours));
			hourly.put("temperature_" + level + "hPa", repeat(10 - 0.0065 * height, hours));
			hourly.put("relative_humidity_" + level + "hPa", repeat(height > 900 ? 100 : 70, hours));
			hourly.put("wind_speed_" + level + "hPa", repeat(30, hours));
		}
		final Map<String, Object> forecast = new HashMap<>();
		forecast.put("elevation", 400.0);
		forecast.put("utc_offset_seconds", 0);
		forecast.put("hourly", hourly);
		return forecast;
	}

	private static List<Double> repeat(final double value, final int times) {
		return java.util.Collections.nCopies(times, value);
	}
}
