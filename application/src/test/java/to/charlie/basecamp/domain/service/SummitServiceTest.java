package to.charlie.basecamp.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.configuration.SummitProperties;
import to.charlie.basecamp.domain.model.entity.SummitEntity;
import to.charlie.basecamp.domain.model.entity.SummitTileEntity;
import to.charlie.basecamp.domain.model.entity.SummitTileId;
import to.charlie.basecamp.infrastructure.dal.dao.SummitDao;
import to.charlie.basecamp.infrastructure.dal.repository.SummitRepository;
import to.charlie.basecamp.infrastructure.dal.repository.SummitTileRepository;
import to.charlie.basecamp.infrastructure.rest.client.OpenMeteoApiClient;
import to.charlie.basecamp.infrastructure.rest.client.OverpassApiClient;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SummitServiceTest {

	private final OverpassApiClient overpass = mock(OverpassApiClient.class);
	private final OpenMeteoApiClient openMeteo = mock(OpenMeteoApiClient.class);
	private final SummitRepository summits = mock(SummitRepository.class);
	private final SummitTileRepository tiles = mock(SummitTileRepository.class);
	private final SummitDao dao = mock(SummitDao.class);
	private final SummitProperties properties = new SummitProperties();
	private final SummitService service = new SummitService(overpass, openMeteo, summits, tiles, dao, properties);

	// What the database holds, and every area Overpass has been asked for.
	private final Map<Long, SummitEntity> stored = new HashMap<>();
	private final Map<SummitTileId, SummitTileEntity> storedTiles = new HashMap<>();
	private final List<double[]> asked = new ArrayList<>();
	private List<OverpassApiClient.Peak> peaks = List.of();

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		when(tiles.findAllById(any())).thenAnswer(call -> {
			final List<SummitTileEntity> found = new ArrayList<>();
			((Iterable<SummitTileId>) call.getArgument(0)).forEach(id -> found.add(storedTiles.get(id)));
			return found.stream().filter(Objects::nonNull).toList();
		});
		when(overpass.getPeaks(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenAnswer(call -> {
			asked.add(new double[]{call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3)});
			return peaks;
		});
		doAnswer(call -> {
			((List<SummitEntity>) call.getArgument(4)).forEach(summit -> stored.put(summit.getOsmId(), summit));
			((List<SummitTileEntity>) call.getArgument(5)).forEach(tile -> storedTiles.put(tile.getId(), tile));
			return null;
		}).when(dao).replaceArea(anyDouble(), anyDouble(), anyDouble(), anyDouble(), anyList(), anyList());
		when(summits.findInArea(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenAnswer(call -> {
			final double south = call.getArgument(0);
			final double west = call.getArgument(1);
			final double north = call.getArgument(2);
			final double east = call.getArgument(3);
			return stored.values().stream()
							.filter(s -> s.getLat() >= south && s.getLat() <= north && s.getLon() >= west && s.getLon() <= east)
							.toList();
		});
	}

	@Test
	void inView_whenAreaNotYetFetched_thenAsksOverpassForItsTilesOnce() {
		peaks = List.of(
						peak(1, 54.454, -3.212, "Scafell Pike", "978"),
						peak(2, 54.527, -3.016, "Helvellyn", "950"),
						// Outside the half-degree tiles asked for, so not kept.
						peak(3, 55.2, -3.0, "Elsewhere", "500"));

		final List<SummitEntity> shown = service.inView(54.4, -3.3, 54.6, -2.9);

		// The two tiles the view touches: 54-54.5 and 54.5-55 north, -3.5 to -2.5 east.
		assertThat(asked).hasSize(1);
		assertThat(asked.getFirst()).containsExactly(54.0, -3.5, 55.0, -2.5);
		assertThat(shown).extracting(SummitEntity::getName).containsExactly("Scafell Pike", "Helvellyn");
		assertThat(stored).doesNotContainKey(3L);

		service.inView(54.4, -3.3, 54.6, -2.9);
		assertThat(asked).hasSize(1);
	}

	@Test
	void inView_whenTilesAreOld_thenFetchedAgain() {
		storedTiles.put(new SummitTileId(108, -7), new SummitTileEntity(new SummitTileId(108, -7),
						Instant.now().minus(properties.getPeaksTtl()).minus(Duration.ofDays(1))));

		service.inView(54.1, -3.4, 54.3, -3.1);

		assertThat(asked).hasSize(1);
	}

	@Test
	void inView_whenTilesAreOldAndOverpassFails_thenTheOldPeaksAreShown() {
		storedTiles.put(new SummitTileId(108, -7), new SummitTileEntity(new SummitTileId(108, -7),
						Instant.now().minus(properties.getPeaksTtl()).minus(Duration.ofDays(1))));
		stored.put(1L, summit(1, 54.2, -3.2, "Old Man", 803.0));
		when(overpass.getPeaks(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenThrow(new ResourceAccessException("timed out"));

		assertThat(service.inView(54.1, -3.4, 54.3, -3.1)).extracting(SummitEntity::getName).containsExactly("Old Man");
	}

	@Test
	void inView_whenAreaNeverFetchedAndOverpassFails_thenFails() {
		when(overpass.getPeaks(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenThrow(new ResourceAccessException("timed out"));

		assertThatThrownBy(() -> service.inView(54.1, -3.4, 54.3, -3.1)).isInstanceOf(ResponseStatusException.class);
	}

	@Test
	void inView_whenAreaTooLarge_thenAsksToZoomIn() {
		assertThatThrownBy(() -> service.inView(50, -6, 58, 2))
						.isInstanceOfSatisfying(ResponseStatusException.class,
										e -> assertThat(e.getStatusCode()).isEqualTo(SummitService.AREA_TOO_LARGE));
		verify(overpass, never()).getPeaks(anyDouble(), anyDouble(), anyDouble(), anyDouble());
	}

	@Test
	void inView_whenAPeakHasNoHeight_thenTheTerrainsIsLookedUpAndKept() {
		peaks = List.of(peak(1, 54.454, -3.212, "Scafell Pike", null));
		when(openMeteo.getElevations(anyList())).thenReturn(List.of(961.0));

		final List<SummitEntity> shown = service.inView(54.4, -3.3, 54.5, -3.1);

		assertThat(shown).singleElement().satisfies(summit -> {
			assertThat(summit.getElevation()).isEqualTo(961.0);
			assertThat(summit.isElevationEstimated()).isTrue();
		});
		verify(summits).saveAll(anyList());
	}

	@Test
	void thin_whenSeveralPeaksShareACell_thenOnlyTheHighest() {
		final List<SummitEntity> all = List.of(
						summit(1, 54.4541, -3.2117, "Scafell Pike", 978.0),
						summit(2, 54.4505, -3.2050, "Broad Crag", 934.0),
						summit(3, 54.5270, -3.0165, "Helvellyn", 950.0));

		// Room for four cells: half-degree rows and one-degree columns, two of each.
		final List<SummitEntity> shown = SummitService.thin(all, 54.0, -3.5, 54.9, -2.6, 4);

		assertThat(shown).extracting(SummitEntity::getName).containsExactly("Scafell Pike", "Helvellyn");
	}

	@Test
	void thin_whenZoomedIn_thenNeighbouringPeaksBothShown() {
		final List<SummitEntity> all = List.of(
						summit(1, 54.4541, -3.2117, "Scafell Pike", 978.0),
						summit(2, 54.4405, -3.2250, "Scafell", 964.0));

		final List<SummitEntity> shown = SummitService.thin(all, 54.43, -3.24, 54.47, -3.19, 50);

		assertThat(shown).hasSize(2);
	}

	@Test
	void thin_whenOneHasNoHeightYet_thenOneWithAHeightBeatsIt() {
		final List<SummitEntity> all = List.of(
						summit(1, 54.4541, -3.2117, null, null),
						summit(2, 54.4505, -3.2050, "Broad Crag", 934.0));

		assertThat(SummitService.thin(all, 54.0, -3.5, 54.9, -2.6, 4))
						.extracting(SummitEntity::getName).containsExactly("Broad Crag");
	}

	private static OverpassApiClient.Peak peak(final long id, final double lat, final double lon, final String name,
	                                           final String ele) {
		final Map<String, String> tags = new HashMap<>();
		tags.put("natural", "peak");
		tags.put("name", name);
		if (ele != null) {
			tags.put("ele", ele);
		}
		return new OverpassApiClient.Peak(id, lat, lon, tags);
	}

	private static SummitEntity summit(final long id, final double lat, final double lon, final String name,
	                                   final Double elevation) {
		return SummitEntity.builder().osmId(id).lat(lat).lon(lon).name(name).elevation(elevation).build();
	}
}
