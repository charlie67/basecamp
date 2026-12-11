package to.charlie.basecamp.infrastructure.mcp;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.domain.model.dto.summit.SummitWeather;
import to.charlie.basecamp.domain.model.dto.summit.SummitWeatherResponse;
import to.charlie.basecamp.domain.model.entity.SummitEntity;
import to.charlie.basecamp.domain.service.SummitService;
import to.charlie.basecamp.domain.service.SummitWeatherService;

import java.time.Instant;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static to.charlie.basecamp.domain.service.SummitService.AREA_TOO_LARGE;

class SummitMcpToolsTest {

	private static final long MIDNIGHT = Instant.parse("2026-07-01T00:00:00Z").getEpochSecond();
	private static final int HOURS = 96;

	private final SummitService summitService = mock(SummitService.class);
	private final SummitWeatherService summitWeatherService = mock(SummitWeatherService.class);
	private final SummitMcpTools tools = new SummitMcpTools(summitService, summitWeatherService);

	@Test
	void listSummits_givesEachSummitInTheArea() {
		when(summitService.inView(54.4, -3.3, 54.5, -3.1)).thenReturn(List.of(
						SummitEntity.builder().osmId(1L).lat(54.454).lon(-3.211).name("Scafell Pike").elevation(977.6).build(),
						SummitEntity.builder().osmId(2L).lat(54.45).lon(-3.2).elevation(640.2).elevationEstimated(true).build()));

		final SummitMcpTools.SummitList list = tools.listSummits(54.4, -3.3, 54.5, -3.1);

		assertThat(list.count()).isEqualTo(2);
		assertThat(list.summits()).containsExactly(
						new SummitMcpTools.Summit(1, "Scafell Pike", 54.454, -3.211, 978, false),
						new SummitMcpTools.Summit(2, null, 54.45, -3.2, 640, true));
	}

	@Test
	void listSummits_whenAreaIsOutOfOrder_thenFailsWithoutAskingForPeaks() {
		assertThatThrownBy(() -> tools.listSummits(54.5, -3.3, 54.4, -3.1))
						.isInstanceOf(IllegalStateException.class)
						.hasMessageContaining("each pair in order")
						.hasNoCause();
		verifyNoInteractions(summitService);
	}

	/** The tool's result carries the message, so it is the reason alone, not the HTTP status. */
	@Test
	void listSummits_whenAreaIsTooLarge_thenFailsWithTheReason() {
		when(summitService.inView(anyDouble(), anyDouble(), anyDouble(), anyDouble()))
						.thenThrow(new ResponseStatusException(AREA_TOO_LARGE, "Area too large to show summits - zoom in"));

		assertThatThrownBy(() -> tools.listSummits(50, -5, 58, 2))
						.isInstanceOf(IllegalStateException.class)
						.hasMessage("Area too large to show summits - zoom in");
	}

	@Test
	void getSummitWeather_givesTheHighestFiveByDefault_eachForTwoDays() {
		weather(LongStream.rangeClosed(1, 8).mapToObj(SummitMcpToolsTest::summit).toList(), 0);

		final SummitMcpTools.SummitWeatherReport report = tools.getSummitWeather(54, -4, 55, -3, null, null, null);

		assertThat(report.summitsInArea()).isEqualTo(8);
		assertThat(report.summits()).extracting(SummitMcpTools.SummitForecast::id).containsExactly(1L, 2L, 3L, 4L, 5L);
		assertThat(report.summits()).allSatisfy(summit -> assertThat(summit.hourly()).hasSize(SummitMcpTools.DEFAULT_HOURS));
	}

	@Test
	void getSummitWeather_givesTheSummitsAskedFor() {
		weather(LongStream.rangeClosed(1, 8).mapToObj(SummitMcpToolsTest::summit).toList(), 0);

		final SummitMcpTools.SummitWeatherReport report = tools.getSummitWeather(54, -4, 55, -3, List.of(7L, 3L, 99L), null, 2);

		assertThat(report.summits()).extracting(SummitMcpTools.SummitForecast::id).containsExactly(3L, 7L);
	}

	@Test
	void getSummitWeather_whenNoneOfTheSummitsAskedForIsInTheArea_thenFails() {
		weather(List.of(summit(1)), 0);

		assertThatThrownBy(() -> tools.getSummitWeather(54, -4, 55, -3, List.of(42L), null, null))
						.isInstanceOf(IllegalArgumentException.class)
						.hasMessageContaining("list_summits");
	}

	@Test
	void getSummitWeather_givesEachHourAtTheAreasLocalTime() {
		weather(List.of(summit(1)), 3600);

		final SummitMcpTools.SummitForecast summit = tools.getSummitWeather(54, -4, 55, -3, null, 1, 2).summits().getFirst();

		assertThat(summit.elevationM()).isEqualTo(901);
		assertThat(summit.modelGroundM()).isEqualTo(400.0);
		assertThat(summit.hourly()).containsExactly(
						new SummitMcpTools.Hour("2026-07-01T01:00+01:00", 5.0, 1.0, 30.0, 100.0, 0.0, true, 850.0, false, null, false),
						new SummitMcpTools.Hour("2026-07-01T02:00+01:00", 5.0, 1.0, 30.0, 100.0, 0.0, true, 850.0, false, null, false));
	}

	@Test
	void getSummitWeather_whenMoreHoursAreAskedForThanForecast_thenGivesThemAll() {
		weather(List.of(summit(1)), 0);

		assertThat(tools.getSummitWeather(54, -4, 55, -3, null, null, 1000).summits().getFirst().hourly()).hasSize(HOURS);
	}

	@Test
	void getSummitWeather_whenASummitHasNoWeather_thenItHasNoHours() {
		final SummitWeather none = new SummitWeather(9, "Dry Fell", 54.5, -3.5, 500, false, List.of(), List.of(), List.of(),
						List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null);
		weather(List.of(summit(1), none), 0);

		final SummitMcpTools.SummitWeatherReport report = tools.getSummitWeather(54, -4, 55, -3, List.of(9L), null, null);

		assertThat(report.summits().getFirst().hourly()).isEmpty();
	}

	@Test
	void getSummitWeather_whenHoursIsNotPositive_thenFails() {
		assertThatThrownBy(() -> tools.getSummitWeather(54, -4, 55, -3, null, null, 0))
						.isInstanceOf(IllegalArgumentException.class);
		verifyNoInteractions(summitWeatherService);
	}

	private void weather(final List<SummitWeather> summits, final int utcOffsetSeconds) {
		final List<Long> times = LongStream.range(0, HOURS).mapToObj(hour -> MIDNIGHT + hour * 3600).toList();
		when(summitWeatherService.getMap(54, -4, 55, -3)).thenReturn(new SummitWeatherResponse(
						"ukmo_seamless", Instant.parse("2026-07-01T00:00:00Z"), utcOffsetSeconds, times, false, 0, summits));
	}

	/** Summit {@code id}, the lower the id the higher it is, in the cloud every hour. */
	private static SummitWeather summit(final long id) {
		return new SummitWeather(id, "Summit " + id, 54.5, -3.5, 901 - id * 0.4, false,
						repeat(5.0), repeat(1.0), repeat(30.0), repeat(100.0), repeat(0.0), repeat(true),
						repeat(850.0), repeat(false), repeat(null), repeat(800.0), repeat(false), 400.0);
	}

	private static <T> List<T> repeat(final T value) {
		return java.util.Collections.nCopies(HOURS, value);
	}
}
