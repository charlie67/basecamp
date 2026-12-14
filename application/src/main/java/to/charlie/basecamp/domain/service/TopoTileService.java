package to.charlie.basecamp.domain.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.domain.model.NationalMap;
import to.charlie.basecamp.domain.model.ProviderEnum;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Set;

/**
 * One topographic layer for the whole world: OS Outdoor in Great Britain, each country's own
 * national map where there is a free one, and Mapbox Outdoors everywhere else.
 * <p>
 * Each tile is taken whole from the first source whose region holds the tile's centre, so a
 * tile across a border shows one map, not a cut between two. The tiles come through
 * {@link MapTileService}, which caches each source's tiles in S3 under its own provider and map,
 * so a tile shared with another layer (OS Outdoor) is cached once. Past a source's deepest zoom
 * its last real tile is enlarged rather than switching to a different map; that enlargement is
 * made from the cached tile each time, and not cached itself.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TopoTileService {

	public static final String MAP = "world";

	/**
	 * The deepest zoom this layer serves. Every source either has it or is enlarged to it. It is
	 * the deepest the 3D view asks for, where OS Outdoor has real tiles.
	 */
	static final int MAX_ZOOM = 19;

	/** The Mapbox style that fills in wherever no national map does. */
	static final String MAPBOX_OUTDOORS = "outdoors-v12";

	/**
	 * The deepest zoom Mapbox is asked for. Its 512px tiles carry a standard tile's detail one
	 * zoom deeper, so this is real detail to {@link #MAX_ZOOM}.
	 */
	private static final int MAPBOX_MAX_ZOOM = MAX_ZOOM - 1;

	/** Below this a tile spans so much that one country's map would cover its neighbours too. */
	private static final int NATIONAL_MIN_ZOOM = 8;

	private static final int TILE_SIZE = 256;

	/**
	 * Where a source applies and which of its zooms it is used for. {@code region} is null for
	 * everywhere. {@code maxZoom} is its deepest real tiles, in the source's own zooms, and
	 * {@code upscaleTo} the deepest of this layer's zooms it is used for, enlarged past
	 * {@code maxZoom}, before the next source takes over. {@code zoomOffset} is how many zooms
	 * up the source's tile for one of ours is: 1 for Mapbox, whose 512px tile at zoom z is drawn
	 * for the area four standard tiles at z + 1 cover, so each of ours is a quarter of one of its.
	 */
	record Source(ProviderEnum provider, String map, String region, int minZoom, int maxZoom, int upscaleTo,
					int zoomOffset) {

		static Source national(final NationalMap map, final String region) {
			return national(map, region, Math.max(map.getMaxZoom(), MAX_ZOOM));
		}

		static Source national(final NationalMap map, final String region, final int upscaleTo) {
			return new Source(ProviderEnum.NATIONAL, map.getId(), region, NATIONAL_MIN_ZOOM, map.getMaxZoom(),
							upscaleTo, 0);
		}

		/** The source's own zoom for a tile of ours at {@code z}: past its deepest, its deepest. */
		int sourceZoom(final int z) {
			return Math.max(0, Math.min(z - zoomOffset, maxZoom));
		}

		boolean covers(final Set<String> regions, final int z) {
			return (region == null || regions.contains(region)) && z >= minZoom && z <= upscaleTo;
		}
	}

	/** In order of preference. The regions are those in {@code national-map-coverage.json}. */
	static final List<Source> SOURCES = List.of(
					// OS publishes Outdoor in Web Mercator from zoom 7.
					new Source(ProviderEnum.OS_MAPS, "Outdoor_3857", "GB", 7, 20, 20, 0),
					Source.national(NationalMap.USGS_TOPO, "US"),
					Source.national(NationalMap.SWISSTOPO, "CH"),
					Source.national(NationalMap.KARTVERKET_TOPO, "NO"),
					Source.national(NationalMap.BKG_TOPPLUS, "DE"),
					Source.national(NationalMap.IGN_PLAN, "FR"),
					Source.national(NationalMap.IGN_ES_MTN, "ES"),
					Source.national(NationalMap.GSI_STD, "JP"),
					Source.national(NationalMap.NRCAN_TOPORAMA, "CA"),
					Source.national(NationalMap.NSW_TOPO, "AU-NSW"),
					Source.national(NationalMap.TASMAP_TOPO, "AU-TAS"),
					// The 1:250k map is too coarse to enlarge, so past zoom 12 Mapbox Outdoors is better.
					Source.national(NationalMap.GA_TOPO, "AU", NationalMap.GA_TOPO.getMaxZoom()),
					// The same tiles as the Mapbox Outdoors layer, so the two share the S3 cache.
					new Source(ProviderEnum.MAP_BOX, MAPBOX_OUTDOORS, null, 0, MAPBOX_MAX_ZOOM, MAX_ZOOM, 1));

	private final MapTileService mapTileService;
	private final NationalMapCoverage coverage;

	public ResponseEntity<byte[]> getTile(final String map, final int z, final int x, final int y) {
		if (!MAP.equals(map) || z < 0 || z > MAX_ZOOM || x < 0 || y < 0 || x >= (1 << z) || y >= (1 << z)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}

		final Set<String> regions = coverage.regionsAt(centreLon(z, x), centreLat(z, y));
		for (final Source source : sources(regions, z)) {
			try {
				final ResponseEntity<byte[]> tile = fetch(source, z, x, y);
				if (tile != null) {
					return tile;
				}
			} catch (final RestClientException | ResponseStatusException | UncheckedIOException e) {
				log.warn("Topo tile {}/{}/{} unavailable from {}/{} - trying the next source", z, x, y,
								source.provider(), source.map(), e);
			}
		}
		throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No source could provide the tile");
	}

	/** The sources to try for a tile, best first. */
	static List<Source> sources(final Set<String> regions, final int z) {
		return SOURCES.stream().filter(source -> source.covers(regions, z)).toList();
	}

	/** The tile from one source, or null when that source has nothing usable. */
	private ResponseEntity<byte[]> fetch(final Source source, final int z, final int x, final int y) {
		final int sourceZ = source.sourceZoom(z);
		final int depth = z - sourceZ;
		if (depth == 0) {
			final ResponseEntity<byte[]> tile = mapTileService.getMapTile(source.provider(), source.map(), z, x, y);
			return tile.getStatusCode().is2xxSuccessful() && tile.getBody() != null ? tile : null;
		}

		final ResponseEntity<byte[]> parent = mapTileService.getMapTile(source.provider(), source.map(),
						sourceZ, x >> depth, y >> depth);
		if (!parent.getStatusCode().is2xxSuccessful() || parent.getBody() == null) {
			return null;
		}
		return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(enlarge(parent.getBody(), depth, x, y));
	}

	/**
	 * The part of a tile {@code depth} zooms up that the tile at {@code x}, {@code y} covers,
	 * as PNG. It is enlarged to a whole 256px tile where it is smaller than that, and otherwise
	 * kept at the size it is, so a high-resolution tile stays sharp on a high-density screen.
	 */
	static byte[] enlarge(final byte[] parent, final int depth, final int x, final int y) {
		try {
			final BufferedImage source = ImageIO.read(new ByteArrayInputStream(parent));
			if (source == null) {
				throw new IOException("Not an image ImageIO can read");
			}
			final int span = source.getWidth() >> depth;
			final int mask = (1 << depth) - 1;
			final int left = (x & mask) * span;
			final int top = (y & mask) * span;

			final int size = Math.max(TILE_SIZE, span);

			final BufferedImage tile = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
			final Graphics2D graphics = tile.createGraphics();
			try {
				graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
				graphics.drawImage(source, 0, 0, size, size, left, top, left + span, top + span, null);
			} finally {
				graphics.dispose();
			}

			final ByteArrayOutputStream out = new ByteArrayOutputStream();
			ImageIO.write(tile, "png", out);
			return out.toByteArray();
		} catch (final IOException e) {
			throw new UncheckedIOException("Could not enlarge a map tile", e);
		}
	}

	static double centreLon(final int z, final int x) {
		return (x + 0.5) / (1 << z) * 360 - 180;
	}

	static double centreLat(final int z, final int y) {
		return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (y + 0.5) / (1 << z)))));
	}
}
