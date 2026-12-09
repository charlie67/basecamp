package to.charlie.basecamp.domain.service;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.configuration.SummitProperties;
import to.charlie.basecamp.domain.model.entity.SummitPreloadAreaEntity;
import to.charlie.basecamp.infrastructure.dal.repository.SummitPreloadAreaRepository;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fetches the peaks of the areas added on the site ahead of anyone looking at them, so that the
 * summits layer shows them without waiting on Overpass, and carries on showing them when it is
 * down. Runs a minute after start-up, daily after that, and whenever an area is added.
 *
 * <p>Each area is taken a block at a time, small enough for a public Overpass server to answer
 * inside its time limit, with a pause between queries so as not to crowd it. Blocks whose tiles
 * are all fresh are skipped without asking anything, so a run costs nothing until the tiles come
 * due for refreshing. A block that keeps failing is left for the next run.
 */
@Component
@Slf4j
public class SummitPreloader {

	private final SummitService summitService;
	private final SummitPreloadAreaRepository areaRepository;
	private final SummitProperties properties;

	// A run can take hours for a large area, so it has a thread of its own rather than holding
	// up the application's other scheduled work.
	private final ExecutorService executor = Executors.newSingleThreadExecutor(
					Thread.ofPlatform().name("summit-preloader").daemon().factory());
	private final AtomicBoolean running = new AtomicBoolean();
	// Set when a run is asked for while one is under way, which then goes round again, so an
	// area added mid-run is not left until tomorrow.
	private final AtomicBoolean requested = new AtomicBoolean();

	public SummitPreloader(final SummitService summitService, final SummitPreloadAreaRepository areaRepository,
	                       final SummitProperties properties) {
		this.summitService = summitService;
		this.areaRepository = areaRepository;
		this.properties = properties;
	}

	@Scheduled(initialDelayString = "${summits.preload-initial-delay:PT1M}", fixedDelayString = "${summits.preload-interval:P1D}")
	public void schedule() {
		start();
	}

	/** Starts a run through every area, or has the one under way go round again once it is done. */
	public void start() {
		requested.set(true);
		if (!running.compareAndSet(false, true)) {
			return;
		}
		executor.execute(() -> {
			try {
				while (requested.getAndSet(false)) {
					for (final SummitPreloadAreaEntity area : areaRepository.findAllByOrderByCreatedAtAsc()) {
						preload(area);
					}
				}
			} catch (final InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (final RuntimeException e) {
				log.error("Preloading summits failed", e);
			} finally {
				running.set(false);
			}
		});
	}

	/** Fetches whatever the area lacks, block by block. */
	void preload(final SummitPreloadAreaEntity area) throws InterruptedException {
		// Removed since the run started.
		if (area.getId() != null && !areaRepository.existsById(area.getId())) {
			return;
		}
		final SummitService.Tiles tiles = SummitService.Tiles.of(area.getSouth(), area.getWest(), area.getNorth(), area.getEast());
		final int block = Math.max(1, (int) Math.round(properties.getPreloadBlockDegrees() * SummitService.TILES_PER_DEGREE));

		int queried = 0;
		int failed = 0;
		for (int row = tiles.firstRow(); row <= tiles.lastRow(); row += block) {
			for (int col = tiles.firstCol(); col <= tiles.lastCol(); col += block) {
				final Outcome outcome = preloadBlock(row, col,
								Math.min(row + block - 1, tiles.lastRow()), Math.min(col + block - 1, tiles.lastCol()));
				if (outcome != Outcome.FRESH) {
					queried++;
				}
				if (outcome == Outcome.FAILED) {
					failed++;
				}
			}
		}
		if (queried > 0) {
			log.info("Preloaded summits for '{}': {} blocks fetched, {} left for the next run", area.getName(), queried - failed, failed);
		}
	}

	private enum Outcome { FRESH, FETCHED, FAILED }

	private Outcome preloadBlock(final int firstRow, final int firstCol, final int lastRow, final int lastCol)
					throws InterruptedException {
		Duration wait = properties.getPreloadPause();
		for (int attempt = 1; attempt <= properties.getPreloadAttempts(); attempt++) {
			try {
				if (!summitService.preload(firstRow, firstCol, lastRow, lastCol)) {
					return Outcome.FRESH;
				}
				Thread.sleep(properties.getPreloadPause());
				return Outcome.FETCHED;
			} catch (final ResponseStatusException e) {
				log.warn("Preloading summits for tiles {},{} to {},{} failed (attempt {} of {})",
								firstRow, firstCol, lastRow, lastCol, attempt, properties.getPreloadAttempts());
				Thread.sleep(wait);
				wait = wait.multipliedBy(2);
			}
		}
		return Outcome.FAILED;
	}

	@PreDestroy
	void shutDown() {
		executor.shutdownNow();
	}
}
