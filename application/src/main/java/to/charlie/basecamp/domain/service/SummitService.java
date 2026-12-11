package to.charlie.basecamp.domain.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClientException;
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

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import static org.springframework.http.HttpStatus.BAD_GATEWAY;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

/**
 * The peaks to show in a view of the map. They come from OpenStreetMap, fetched from Overpass a
 * half-degree tile at a time the first time an area is looked at, and kept.
 *
 * <p>An area of mountains holds far more peaks than can be shown, many of them bumps on a ridge.
 * So the view is cut into cells on a grid fixed to the globe, coarser the more ground it takes
 * in, and each cell shows only its highest peak. A peak with a cell to itself is shown whatever
 * its height, and with the grid fixed, panning does not swap one peak for another.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SummitService {

	/** Asked for more ground than the peaks are fetched for at once. */
	public static final HttpStatusCode AREA_TOO_LARGE = HttpStatusCode.valueOf(422);

	/** Tiles are half a degree each way. */
	static final int TILES_PER_DEGREE = 2;

	/**
	 * Row spacings the cells can take, in hundredths of a degree, finest first. Columns are
	 * twice as wide in degrees, which makes the cells roughly square at British latitudes.
	 */
	private static final int[] CELL_STEPS = {1, 2, 5, 10, 25, 50, 100, 200};
	private static final int LON_STEP_FACTOR = 2;

	/** How many points Open-Meteo's elevation API takes at once. */
	private static final int ELEVATIONS_PER_REQUEST = 100;

	/** Highest first; where a peak's height is still unknown, any peak whose height is known beats it. */
	private static final Comparator<SummitEntity> HIGHEST_FIRST = Comparator
					.comparing((SummitEntity summit) -> summit.getElevation() == null ? Double.NEGATIVE_INFINITY : summit.getElevation())
					.reversed()
					.thenComparing(summit -> summit.getName() == null)
					.thenComparing(SummitEntity::getOsmId);

	private final OverpassApiClient overpassApiClient;
	private final OpenMeteoApiClient openMeteoApiClient;
	private final SummitRepository summitRepository;
	private final SummitTileRepository summitTileRepository;
	private final SummitDao summitDao;
	private final SummitProperties properties;

	// One Overpass query at a time, so two overlapping views do not both fetch what they share.
	private final Lock fetchLock = new ReentrantLock();

	/**
	 * Refuses an area whose edges are out of range or out of order. Written so that NaN fails
	 * too, which a plain range check would let through.
	 */
	public static void checkArea(final double south, final double west, final double north, final double east) {
		if (!(Math.abs(south) <= 90) || !(Math.abs(north) <= 90) || !(Math.abs(west) <= 180) || !(Math.abs(east) <= 180)
						|| !(south < north) || !(west < east)) {
			throw new ResponseStatusException(BAD_REQUEST,
							"south and north must be within ±90, west and east within ±180, and each pair in order");
		}
	}

	/** The peaks to show in the area, highest first, each with a height. */
	public List<SummitEntity> inView(final double south, final double west, final double north, final double east) {
		ensureFetched(south, west, north, east);
		final List<SummitEntity> shown = thin(summitRepository.findInArea(south, west, north, east),
						south, west, north, east, properties.getMaxSummits());
		fillElevations(shown);
		return shown.stream().filter(summit -> summit.getElevation() != null).toList();
	}

	/** The highest peak in each cell of the grid that fits the area into {@code max} cells or fewer. */
	static List<SummitEntity> thin(final List<SummitEntity> summits, final double south, final double west,
	                               final double north, final double east, final int max) {
		int step = CELL_STEPS[CELL_STEPS.length - 1];
		for (final int candidate : CELL_STEPS) {
			final long rows = Math.floorDiv((long) Math.floor(north * 100), candidate) - Math.floorDiv((long) Math.floor(south * 100), candidate) + 1;
			final int lonStep = candidate * LON_STEP_FACTOR;
			final long cols = Math.floorDiv((long) Math.floor(east * 100), lonStep) - Math.floorDiv((long) Math.floor(west * 100), lonStep) + 1;
			if (rows * cols <= max) {
				step = candidate;
				break;
			}
		}

		final int latStep = step;
		final int lonStep = step * LON_STEP_FACTOR;
		final Map<Long, SummitEntity> best = new HashMap<>();
		for (final SummitEntity summit : summits) {
			final long row = Math.floorDiv((long) Math.floor(summit.getLat() * 100), latStep);
			final long col = Math.floorDiv((long) Math.floor(summit.getLon() * 100), lonStep);
			best.merge(row * 1_000_000L + col, summit, (one, other) -> HIGHEST_FIRST.compare(one, other) <= 0 ? one : other);
		}
		return best.values().stream().sorted(HIGHEST_FIRST).limit(max).toList();
	}

	/**
	 * Fetches the peaks of every tile in the area that has none yet, or only old ones. Old ones are
	 * kept and shown when Overpass cannot be reached.
	 */
	private void ensureFetched(final double south, final double west, final double north, final double east) {
		final int firstRow = tile(south);
		final int lastRow = tile(north);
		final int firstCol = tile(west);
		final int lastCol = tile(east);
		if ((long) (lastRow - firstRow + 1) * (lastCol - firstCol + 1) > properties.getMaxTiles()) {
			throw new ResponseStatusException(AREA_TOO_LARGE, "Area too large to show summits - zoom in");
		}
		fetchStale(firstRow, firstCol, lastRow, lastCol, true);
	}

	/**
	 * Fetches, ahead of anyone looking, the peaks of the tiles in a block that has none yet or only
	 * old ones, in one query. For {@link SummitPreloader}, which keeps the blocks small enough for
	 * Overpass to answer.
	 *
	 * @return whether Overpass was asked, which it is not when every tile is fresh
	 * @throws ResponseStatusException when Overpass could not be reached
	 */
	boolean preload(final int firstRow, final int firstCol, final int lastRow, final int lastCol) {
		return fetchStale(firstRow, firstCol, lastRow, lastCol, false);
	}

	/**
	 * Fetches the peaks of the tiles in the block that have none yet, or only old ones.
	 *
	 * @param fallBack whether to carry on with the peaks already held when Overpass cannot be
	 *                 reached, as long as every tile has some
	 * @return whether Overpass was asked
	 */
	private boolean fetchStale(final int firstRow, final int firstCol, final int lastRow, final int lastCol,
	                           final boolean fallBack) {
		final List<SummitTileId> ids = new ArrayList<>();
		for (int row = firstRow; row <= lastRow; row++) {
			for (int col = firstCol; col <= lastCol; col++) {
				ids.add(new SummitTileId(row, col));
			}
		}

		fetchLock.lock();
		try {
			final Instant oldestFresh = Instant.now().minus(properties.getPeaksTtl());
			final Map<SummitTileId, Instant> fetched = new HashMap<>();
			summitTileRepository.findAllById(ids).forEach(tile -> fetched.put(tile.getId(), tile.getFetchedAt()));
			final List<SummitTileId> missing = ids.stream()
							.filter(id -> !fetched.containsKey(id) || fetched.get(id).isBefore(oldestFresh))
							.toList();
			if (missing.isEmpty()) {
				return false;
			}

			// One query for the lot, covering the rectangle around every tile that is missing.
			// Any fresh tile inside it is refreshed along with them, which costs nothing extra.
			final int minRow = missing.stream().mapToInt(SummitTileId::getLatIndex).min().orElseThrow();
			final int maxRow = missing.stream().mapToInt(SummitTileId::getLatIndex).max().orElseThrow();
			final int minCol = missing.stream().mapToInt(SummitTileId::getLonIndex).min().orElseThrow();
			final int maxCol = missing.stream().mapToInt(SummitTileId::getLonIndex).max().orElseThrow();
			try {
				fetchArea(minRow, minCol, maxRow, maxCol);
			} catch (final ResponseStatusException e) {
				// Peaks hardly change, so ones held past their refresh are as good as new while
				// Overpass cannot be reached. Only an area never fetched has nothing to show.
				if (fallBack && missing.stream().allMatch(fetched::containsKey)) {
					log.warn("Showing peaks held for {} tiles past their refresh, as Overpass could not be reached", missing.size());
					return true;
				}
				throw e;
			}
			return true;
		} finally {
			fetchLock.unlock();
		}
	}

	/** The tile row or column a latitude or longitude falls in. */
	static int tile(final double degrees) {
		return (int) Math.floor(degrees * TILES_PER_DEGREE);
	}

	/**
	 * The tiles an area takes in, inclusive. Its north and east edges are exclusive, so an area
	 * ending on a tile's edge takes in none of the tile beyond it.
	 */
	record Tiles(int firstRow, int firstCol, int lastRow, int lastCol) {

		static Tiles of(final double south, final double west, final double north, final double east) {
			return new Tiles(tile(south), tile(west), tile(Math.nextDown(north)), tile(Math.nextDown(east)));
		}

		int count() {
			return (lastRow - firstRow + 1) * (lastCol - firstCol + 1);
		}
	}

	private void fetchArea(final int minRow, final int minCol, final int maxRow, final int maxCol) {
		final double south = (double) minRow / TILES_PER_DEGREE;
		final double north = (double) (maxRow + 1) / TILES_PER_DEGREE;
		final double west = (double) minCol / TILES_PER_DEGREE;
		final double east = (double) (maxCol + 1) / TILES_PER_DEGREE;
		log.info("Fetching peaks from Overpass for {} tiles: south={} west={} north={} east={}",
						(maxRow - minRow + 1) * (maxCol - minCol + 1), south, west, north, east);

		final List<OverpassApiClient.Peak> peaks;
		try {
			peaks = overpassApiClient.getPeaks(Math.max(south, -90), Math.max(west, -180), Math.min(north, 90), Math.min(east, 180));
		} catch (final HttpClientErrorException.TooManyRequests | HttpServerErrorException e) {
			// Overpass turns clients away when it is busy, with a 429 or any of several 5xx.
			log.warn("Every Overpass server is busy, fetching peaks", e);
			throw new ResponseStatusException(SERVICE_UNAVAILABLE, "Peak data is busy - try again shortly", e);
		} catch (final RestClientException e) {
			log.error("Failed to fetch peaks from Overpass", e);
			throw new ResponseStatusException(BAD_GATEWAY, "Peak data unavailable", e);
		}

		// Half-open, as the tiles are, so a peak on the edge belongs to the area on one side alone.
		final List<SummitEntity> summits = peaks.stream()
						.filter(peak -> peak.lat() >= south && peak.lat() < north && peak.lon() >= west && peak.lon() < east)
						.map(SummitService::summit)
						.toList();
		final Instant now = Instant.now();
		final List<SummitTileEntity> tiles = new ArrayList<>();
		for (int row = minRow; row <= maxRow; row++) {
			for (int col = minCol; col <= maxCol; col++) {
				tiles.add(new SummitTileEntity(new SummitTileId(row, col), now));
			}
		}
		summitDao.replaceArea(south, west, north, east, summits, tiles);
		log.info("Stored {} peaks", summits.size());
	}

	private static SummitEntity summit(final OverpassApiClient.Peak peak) {
		final Map<String, String> tags = peak.tags();
		final String name = tags.getOrDefault("name", tags.get("name:en"));
		return SummitEntity.builder()
						.osmId(peak.id())
						.lat(peak.lat())
						.lon(peak.lon())
						.name(name == null || name.isBlank() ? null : name.strip())
						.elevation(OsmElevation.parse(tags.get("ele")))
						.elevationEstimated(false)
						.build();
	}

	/**
	 * Gives the peaks OpenStreetMap has no height for the terrain's height there. Only done once
	 * a peak is shown: most of them never are, and asking for every one would cost a call each.
	 * A peak that still has none afterwards is left out of the view.
	 */
	private void fillElevations(final List<SummitEntity> summits) {
		final List<SummitEntity> unknown = summits.stream().filter(summit -> summit.getElevation() == null).toList();
		if (unknown.isEmpty()) {
			return;
		}
		try {
			for (int from = 0; from < unknown.size(); from += ELEVATIONS_PER_REQUEST) {
				final List<SummitEntity> batch = unknown.subList(from, Math.min(from + ELEVATIONS_PER_REQUEST, unknown.size()));
				final List<Double> elevations = openMeteoApiClient.getElevations(
								batch.stream().map(summit -> new double[]{summit.getLat(), summit.getLon()}).toList());
				for (int i = 0; i < batch.size(); i++) {
					batch.get(i).setElevation(elevations.get(i));
					batch.get(i).setElevationEstimated(true);
				}
				summitRepository.saveAll(batch.stream().filter(summit -> summit.getElevation() != null).toList());
			}
		} catch (final RestClientException e) {
			log.warn("Failed to look up the heights of {} peaks", unknown.size(), e);
		}
	}

}
