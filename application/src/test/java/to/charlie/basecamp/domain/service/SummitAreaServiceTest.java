package to.charlie.basecamp.domain.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.configuration.SummitProperties;
import to.charlie.basecamp.domain.model.dto.summit.SummitAreaRequest;
import to.charlie.basecamp.domain.model.dto.summit.SummitAreaResponse;
import to.charlie.basecamp.domain.model.entity.SummitPreloadAreaEntity;
import to.charlie.basecamp.infrastructure.dal.repository.SummitPreloadAreaRepository;
import to.charlie.basecamp.infrastructure.dal.repository.SummitTileRepository;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SummitAreaServiceTest {

	private final SummitPreloadAreaRepository areas = mock(SummitPreloadAreaRepository.class);
	private final SummitTileRepository tiles = mock(SummitTileRepository.class);
	private final SummitPreloader preloader = mock(SummitPreloader.class);
	private final SummitAreaService service = new SummitAreaService(areas, tiles, preloader, new SummitProperties());

	@Test
	void add_whenValid_thenSavedAndFetchingStarts() {
		when(areas.save(any())).thenAnswer(call -> {
			final SummitPreloadAreaEntity area = call.getArgument(0);
			area.setId(7L);
			return area;
		});

		// The Lake District: a degree by a degree and a half, ending on tile edges.
		final SummitAreaResponse added = service.add(new SummitAreaRequest("  Lake District ", 54.0, -3.5, 55.0, -2.5));

		assertThat(added.id()).isEqualTo(7);
		assertThat(added.name()).isEqualTo("Lake District");
		assertThat(added.tiles()).isEqualTo(4);
		verify(preloader).start();
	}

	@Test
	void add_whenNameMissingOrEdgesOutOfOrder_thenRefused() {
		assertThatThrownBy(() -> service.add(new SummitAreaRequest(" ", 54.0, -3.5, 55.0, -2.5)))
						.isInstanceOf(ResponseStatusException.class);
		assertThatThrownBy(() -> service.add(new SummitAreaRequest("Lakes", 55.0, -3.5, 54.0, -2.5)))
						.isInstanceOf(ResponseStatusException.class);
		assertThatThrownBy(() -> service.add(new SummitAreaRequest("Lakes", null, -3.5, 55.0, -2.5)))
						.isInstanceOf(ResponseStatusException.class);
		verify(areas, never()).save(any());
	}

	@Test
	void add_whenTooLarge_thenRefused() {
		// All of Europe, near enough.
		assertThatThrownBy(() -> service.add(new SummitAreaRequest("Europe", 35.0, -10.0, 70.0, 40.0)))
						.isInstanceOf(ResponseStatusException.class);
		verify(preloader, never()).start();
	}

	@Test
	void list_thenEachAreaWithHowManyOfItsTilesAreFetched() {
		when(areas.findAllByOrderByCreatedAtAsc()).thenReturn(List.of(SummitPreloadAreaEntity.builder()
						.id(1L).name("Snowdonia").south(52.9).west(-4.3).north(53.3).east(-3.7).createdAt(Instant.now()).build()));
		when(tiles.countFetchedSince(eq(105), eq(-9), eq(106), eq(-8), any())).thenReturn(3L);

		assertThat(service.list()).singleElement().satisfies(area -> {
			assertThat(area.tiles()).isEqualTo(4);
			assertThat(area.tilesFetched()).isEqualTo(3);
		});
	}
}
