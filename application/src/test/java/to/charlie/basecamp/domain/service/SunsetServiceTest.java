package to.charlie.basecamp.domain.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import to.charlie.basecamp.configuration.SunsetProperties;
import to.charlie.basecamp.domain.model.SunEvent;
import to.charlie.basecamp.domain.model.dto.sunset.SunsetDay;
import to.charlie.basecamp.domain.model.dto.sunset.SunsetForecastResponse;
import to.charlie.basecamp.domain.model.entity.SunsetCellId;
import to.charlie.basecamp.domain.model.entity.SunsetHistoryEntity;
import to.charlie.basecamp.domain.model.entity.SunsetHistoryId;
import to.charlie.basecamp.infrastructure.dal.repository.SunsetHistoryRepository;
import to.charlie.basecamp.infrastructure.dal.repository.SunsetWeatherRepository;
import to.charlie.basecamp.infrastructure.rest.client.OpenMeteoApiClient;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SunsetServiceTest {

	private static final String MODEL = "ukmo_seamless";
	private static final long HOUR = 3600;
	// A summer's day in London, asked about once the clocks have gone back.
	private static final LocalDate DATE = LocalDate.of(2025, 6, 10);
	private static final double LAT = 51.5;
	private static final double LON = -0.1;

	private final OpenMeteoApiClient client = mock(OpenMeteoApiClient.class);
	private final SunsetHistoryRepository historyRepository = mock(SunsetHistoryRepository.class);
	private final SunsetProperties properties = new SunsetProperties();
	private final SunsetService service = new SunsetService(client, mock(SunsetWeatherRepository.class), historyRepository,
					new SunsetScorer(), properties, new SimpleMeterRegistry());

	private final SunsetHistoryId id = SunsetHistoryId.of(SunsetCellId.containing(LAT, LON, SunEvent.SUNSET), DATE);

	@BeforeEach
	void setUp() {
		properties.setModels(List.of(MODEL));
		when(historyRepository.findById(any())).thenReturn(Optional.empty());
		when(historyRepository.save(any())).thenAnswer(call -> call.getArgument(0));
		when(client.getPastForecast(anyDouble(), anyDouble(), anyList(), any(), any(), anyString()))
						.thenReturn(forecast(DATE.minusDays(1), 3));
		when(client.getPastCloud(anyList(), anyList(), any(), any()))
						.thenAnswer(call -> ((List<?>) call.getArgument(0)).stream().map(point -> cloud(DATE.minusDays(1), 3)).toList());
	}

	@Test
	void scoresOnlyTheDayAskedAboutFromTheDaysEitherSideOfIt() {
		final SunsetForecastResponse response = service.getPast(SunEvent.SUNSET, LAT, LON, DATE);

		final List<SunsetDay> days = response.models().getFirst().days();
		assertThat(days).extracting(SunsetDay::date).containsExactly(DATE);
		assertThat(days.getFirst().time()).isEqualTo(sunset(DATE));
		verify(client).getPastForecast(LAT, LON, List.of(MODEL), DATE.minusDays(1), DATE.plusDays(1), "sunset");
		// One day's bearing, so one day's worth of points along it.
		verify(client).getPastCloud(argThat(points -> points.size() == SunsetScorer.PATH_POINTS_KM.size()),
						eq(List.of(MODEL)), eq(DATE.minusDays(1)), eq(DATE.plusDays(1)));
	}

	@Test
	void givesTheOffsetTheClocksShowedOnTheDayRatherThanToday() {
		final SunsetForecastResponse response = service.getPast(SunEvent.SUNSET, LAT, LON, DATE);

		// Open-Meteo said GMT, as it is now, but London was on BST that day.
		assertThat(response.utcOffsetSeconds()).isEqualTo(3600);
	}

	@Test
	void keepsAPastDayForGoodHoweverLongAgoItWasFetched() {
		when(historyRepository.findById(id)).thenReturn(Optional.of(cached(Instant.parse("2025-06-11T00:00:00Z"), MODEL)));

		final SunsetForecastResponse response = service.getPast(SunEvent.SUNSET, LAT, LON, DATE);

		assertThat(response.models().getFirst().days()).hasSize(1);
		verify(client, never()).getPastForecast(anyDouble(), anyDouble(), anyList(), any(), any(), anyString());
	}

	@Test
	void refetchesAPastDayCachedForOtherModels() {
		when(historyRepository.findById(id)).thenReturn(Optional.of(cached(Instant.now(), "gfs_seamless")));

		service.getPast(SunEvent.SUNSET, LAT, LON, DATE);

		verify(client).getPastForecast(anyDouble(), anyDouble(), anyList(), any(), any(), anyString());
	}

	@Test
	void fallsBackToTheResponsesOwnOffsetWithoutATimeZone() {
		assertThat(SunsetService.offsetOn(Map.of("utc_offset_seconds", 7200), DATE)).isEqualTo(7200);
		assertThat(SunsetService.offsetOn(Map.of("utc_offset_seconds", 7200, "timezone", "Not/AZone"), DATE)).isEqualTo(7200);
	}

	private SunsetHistoryEntity cached(final Instant fetchedAt, final String models) {
		return SunsetHistoryEntity.builder()
						.id(id)
						.fetchedAt(fetchedAt)
						.models(models)
						.forecast(forecast(DATE.minusDays(1), 3))
						.path(Collections.nCopies(SunsetScorer.PATH_POINTS_KM.size(), cloud(DATE.minusDays(1), 3)))
						.build();
	}

	private static long midnight(final LocalDate date) {
		return date.atStartOfDay().toEpochSecond(ZoneOffset.UTC);
	}

	private static long sunset(final LocalDate date) {
		return midnight(date) + 20 * HOUR + HOUR / 4;
	}

	/** A fine evening on each day from {@code first}, as Open-Meteo answers for one model in London. */
	private static Map<String, Object> forecast(final LocalDate first, final int days) {
		final Map<String, Object> hourly = hourly(first, days);
		hourly.put("cloud_cover_high", constant(50, days));
		hourly.put("relative_humidity_2m", constant(50, days));
		hourly.put("visibility", constant(30_000, days));
		hourly.put("precipitation", constant(0, days));
		hourly.put("pressure_msl", constant(1010, days));

		final List<Number> midnights = new ArrayList<>();
		final List<Number> sunsets = new ArrayList<>();
		for (int day = 0; day < days; day++) {
			midnights.add(midnight(first.plusDays(day)));
			sunsets.add(sunset(first.plusDays(day)));
		}
		return Map.of("utc_offset_seconds", 0, "timezone", "Europe/London", "hourly", hourly,
						"daily", Map.of("time", midnights, "sunset", sunsets));
	}

	private static Map<String, Object> cloud(final LocalDate first, final int days) {
		return Map.of("hourly", hourly(first, days));
	}

	private static Map<String, Object> hourly(final LocalDate first, final int days) {
		final List<Number> times = new ArrayList<>();
		for (int hour = 0; hour < 24 * days; hour++) {
			times.add(midnight(first) + hour * HOUR);
		}
		final Map<String, Object> hourly = new HashMap<>();
		hourly.put("time", times);
		hourly.put("cloud_cover_mid", constant(10, days));
		hourly.put("cloud_cover_low", constant(0, days));
		return hourly;
	}

	private static List<Number> constant(final double value, final int days) {
		return Collections.nCopies(24 * days, value);
	}
}
