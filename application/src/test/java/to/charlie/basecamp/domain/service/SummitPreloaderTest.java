package to.charlie.basecamp.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.configuration.SummitProperties;
import to.charlie.basecamp.domain.model.entity.SummitPreloadAreaEntity;
import to.charlie.basecamp.infrastructure.dal.repository.SummitPreloadAreaRepository;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SummitPreloaderTest {

	private final SummitService summitService = mock(SummitService.class);
	private final SummitPreloadAreaRepository areas = mock(SummitPreloadAreaRepository.class);
	private final SummitProperties properties = new SummitProperties();
	private final SummitPreloader preloader = new SummitPreloader(summitService, areas, properties);

	// Every block asked for, as {firstRow, firstCol, lastRow, lastCol}.
	private final List<int[]> asked = new ArrayList<>();

	@BeforeEach
	void setUp() {
		properties.setPreloadPause(Duration.ZERO);
		when(areas.existsById(anyLong())).thenReturn(true);
		when(summitService.preload(anyInt(), anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
			asked.add(new int[]{call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3)});
			return true;
		});
	}

	@Test
	void preload_whenAreaSpansSeveralBlocks_thenEachTileIsInExactlyOneBlock() throws InterruptedException {
		// 3° by 2.5°: six tiles by five, in blocks of four by four.
		preloader.preload(area(54.0, -4.0, 57.0, -1.5));

		assertThat(asked).containsExactly(
						new int[]{108, -8, 111, -5}, new int[]{108, -4, 111, -4},
						new int[]{112, -8, 113, -5}, new int[]{112, -4, 113, -4});
	}

	@Test
	void preload_whenABlockKeepsFailing_thenTriedAgainThenLeftAndTheRestCarryOn() throws InterruptedException {
		// One tile to a block.
		properties.setPreloadBlockDegrees(0.5);
		when(summitService.preload(108, -8, 108, -8)).thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
		when(summitService.preload(108, -7, 108, -7)).thenReturn(true);

		preloader.preload(area(54.0, -4.0, 54.5, -3.0));

		verify(summitService, times(3)).preload(108, -8, 108, -8);
		verify(summitService, times(1)).preload(108, -7, 108, -7);
	}

	@Test
	void preload_whenTheAreaWasRemovedSinceTheRunStarted_thenSkipped() throws InterruptedException {
		when(areas.existsById(1L)).thenReturn(false);

		preloader.preload(area(54.0, -4.0, 57.0, -1.5));

		verify(summitService, never()).preload(anyInt(), anyInt(), anyInt(), anyInt());
	}

	private static SummitPreloadAreaEntity area(final double south, final double west, final double north, final double east) {
		return SummitPreloadAreaEntity.builder().id(1L).name("Test").south(south).west(west).north(north).east(east).build();
	}
}
