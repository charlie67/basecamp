package to.charlie.basecamp.domain.service;

import lombok.RequiredArgsConstructor;
import org.locationtech.proj4j.CRSFactory;
import org.locationtech.proj4j.CoordinateReferenceSystem;
import org.locationtech.proj4j.CoordinateTransform;
import org.locationtech.proj4j.CoordinateTransformFactory;
import org.locationtech.proj4j.ProjCoordinate;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import to.charlie.basecamp.domain.model.ProviderEnum;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Draws a Web Mercator tile from OS's British National Grid (EPSG:27700) tiles.
 * <p>
 * OS publishes its styles in both projections, but the British National Grid tiles are the ones
 * the map has always used, and they are drawn differently from OS's Web Mercator ones. So the
 * Topographic layer takes the same tiles, through {@link MapTileService} and so through the same
 * S3 cache, and resamples them onto the Web Mercator tile.
 */
@Component
@RequiredArgsConstructor
public class BritishNationalGridReprojector {

	/** OS's EPSG:27700 tile matrix, as the frontend's British National Grid map has it. */
	static final double ORIGIN_EASTING = -238375.0;
	static final double ORIGIN_NORTHING = 1376256.0;
	static final double[] RESOLUTIONS = {896, 448, 224, 112, 56, 28, 14, 7, 3.5, 1.75, 0.875, 0.4375, 0.21875, 0.109375};
	/** Where OS has tiles; outside it there is nothing to ask for. */
	private static final double MAX_EASTING = 900000.0;
	private static final double MIN_NORTHING = 0.0;

	private static final int TILE_SIZE = 256;
	/** The tile is transformed exactly at every GRID-th pixel and interpolated between. */
	private static final int GRID = 16;
	/** More would mean a zoom far from any the grid has, which the level choice rules out. */
	private static final int MAX_SOURCE_TILES = 16;
	private static final double WEB_MERCATOR_HALF_WIDTH = 20037508.342789244;

	private static final CRSFactory CRS_FACTORY = new CRSFactory();
	private static final CoordinateReferenceSystem WGS84 =
					CRS_FACTORY.createFromParameters("WGS84", "+proj=longlat +datum=WGS84 +no_defs");
	// The same definition, datum shift included, as the frontend gives proj4.
	private static final CoordinateReferenceSystem BRITISH_NATIONAL_GRID = CRS_FACTORY.createFromParameters("EPSG:27700",
					"+proj=tmerc +lat_0=49 +lon_0=-2 +k=0.9996012717 +x_0=400000 +y_0=-100000 +ellps=airy "
									+ "+towgs84=446.448,-125.157,542.06,0.15,0.247,0.842,-20.489 +units=m +no_defs");

	private final MapTileService mapTileService;

	/**
	 * The Web Mercator tile at {@code z}, {@code x}, {@code y}, as PNG, drawn from the British
	 * National Grid tiles of {@code map}, which has levels 0 to {@code maxLevel}.
	 *
	 * @throws RestClientException or {@link UncheckedIOException} when a tile it needs cannot be had
	 */
	public byte[] tile(final String map, final int maxLevel, final int z, final int x, final int y) {
		final double span = 2 * WEB_MERCATOR_HALF_WIDTH / (1L << z);
		final double left = -WEB_MERCATOR_HALF_WIDTH + x * span;
		final double top = WEB_MERCATOR_HALF_WIDTH - y * span;
		final double webResolution = span / TILE_SIZE;
		final double groundResolution = webResolution * Math.cos(Math.toRadians(latitude(top - span / 2)));
		final int level = level(groundResolution, maxLevel);
		final double resolution = RESOLUTIONS[level];

		// Where each grid point falls, in pixels of the whole British National Grid level.
		final CoordinateTransform toGrid = new CoordinateTransformFactory().createTransform(WGS84, BRITISH_NATIONAL_GRID);
		final int points = TILE_SIZE / GRID + 1;
		final double[][] gridX = new double[points][points];
		final double[][] gridY = new double[points][points];
		double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
		final ProjCoordinate in = new ProjCoordinate();
		final ProjCoordinate out = new ProjCoordinate();
		for (int j = 0; j < points; j++) {
			for (int i = 0; i < points; i++) {
				in.x = Math.toDegrees((left + i * GRID * webResolution) / WEB_MERCATOR_HALF_WIDTH * Math.PI);
				in.y = latitude(top - j * GRID * webResolution);
				toGrid.transform(in, out);
				gridX[j][i] = (out.x - ORIGIN_EASTING) / resolution;
				gridY[j][i] = (ORIGIN_NORTHING - out.y) / resolution;
				minX = Math.min(minX, gridX[j][i]);
				maxX = Math.max(maxX, gridX[j][i]);
				minY = Math.min(minY, gridY[j][i]);
				maxY = Math.max(maxY, gridY[j][i]);
			}
		}

		// The source tiles under it, side by side in one image. One past either edge, for the
		// interpolation at the border.
		final int firstColumn = (int) Math.floor((minX - 1) / TILE_SIZE);
		final int lastColumn = (int) Math.floor((maxX + 1) / TILE_SIZE);
		final int firstRow = (int) Math.floor((minY - 1) / TILE_SIZE);
		final int lastRow = (int) Math.floor((maxY + 1) / TILE_SIZE);
		final int columns = lastColumn - firstColumn + 1;
		final int rows = lastRow - firstRow + 1;
		if (columns * rows > MAX_SOURCE_TILES) {
			throw new IllegalStateException("Tile " + z + "/" + x + "/" + y + " would need " + columns * rows + " source tiles");
		}
		final int width = columns * TILE_SIZE;
		final int[] mosaic = new int[width * rows * TILE_SIZE];
		for (int row = firstRow; row <= lastRow; row++) {
			for (int column = firstColumn; column <= lastColumn; column++) {
				if (!exists(level, column, row)) {
					continue;
				}
				final BufferedImage source = read(map, level, column, row);
				final int offset = (row - firstRow) * TILE_SIZE * width + (column - firstColumn) * TILE_SIZE;
				source.getRGB(0, 0, TILE_SIZE, TILE_SIZE, mosaic, offset, width);
			}
		}

		final BufferedImage tile = new BufferedImage(TILE_SIZE, TILE_SIZE, BufferedImage.TYPE_INT_ARGB);
		final int originX = firstColumn * TILE_SIZE;
		final int originY = firstRow * TILE_SIZE;
		for (int py = 0; py < TILE_SIZE; py++) {
			final int j = Math.min(py / GRID, points - 2);
			final double v = (py + 0.5 - j * GRID) / GRID;
			for (int px = 0; px < TILE_SIZE; px++) {
				final int i = Math.min(px / GRID, points - 2);
				final double u = (px + 0.5 - i * GRID) / GRID;
				final double sx = bilinear(gridX, i, j, u, v) - originX - 0.5;
				final double sy = bilinear(gridY, i, j, u, v) - originY - 0.5;
				tile.setRGB(px, py, sample(mosaic, width, rows * TILE_SIZE, sx, sy));
			}
		}
		return png(tile);
	}

	/** The level whose resolution is nearest the tile's, by ratio. */
	static int level(final double groundResolution, final int maxLevel) {
		int nearest = 0;
		for (int i = 1; i <= maxLevel; i++) {
			if (Math.abs(Math.log(RESOLUTIONS[i] / groundResolution)) < Math.abs(Math.log(RESOLUTIONS[nearest] / groundResolution))) {
				nearest = i;
			}
		}
		return nearest;
	}

	private static boolean exists(final int level, final int column, final int row) {
		final double tileSpan = RESOLUTIONS[level] * TILE_SIZE;
		// The tile's west edge must be short of the grid's east edge, and its top above its bottom.
		return column >= 0 && row >= 0
						&& ORIGIN_EASTING + column * tileSpan < MAX_EASTING
						&& ORIGIN_NORTHING - row * tileSpan > MIN_NORTHING;
	}

	private BufferedImage read(final String map, final int level, final int column, final int row) {
		final ResponseEntity<byte[]> response = mapTileService.getMapTile(ProviderEnum.OS_MAPS, map, level, column, row);
		if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
			throw new RestClientException("OS sent " + response.getStatusCode() + " for " + map + "/" + level + "/" + column + "/" + row);
		}
		try {
			final BufferedImage image = ImageIO.read(new ByteArrayInputStream(response.getBody()));
			if (image == null || image.getWidth() != TILE_SIZE || image.getHeight() != TILE_SIZE) {
				throw new IOException("Not a " + TILE_SIZE + "px tile: " + map + "/" + level + "/" + column + "/" + row);
			}
			return image;
		} catch (final IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static double bilinear(final double[][] grid, final int i, final int j, final double u, final double v) {
		final double top = grid[j][i] + (grid[j][i + 1] - grid[j][i]) * u;
		final double bottom = grid[j + 1][i] + (grid[j + 1][i + 1] - grid[j + 1][i]) * u;
		return top + (bottom - top) * v;
	}

	/** The colour at a point between pixel centres, blended from the four around it. */
	static int sample(final int[] pixels, final int width, final int height, final double x, final double y) {
		final int x0 = (int) Math.floor(x);
		final int y0 = (int) Math.floor(y);
		final double fx = x - x0;
		final double fy = y - y0;
		int result = 0;
		for (int shift = 0; shift < 32; shift += 8) {
			final double a = channel(pixels, width, height, x0, y0, shift);
			final double b = channel(pixels, width, height, x0 + 1, y0, shift);
			final double c = channel(pixels, width, height, x0, y0 + 1, shift);
			final double d = channel(pixels, width, height, x0 + 1, y0 + 1, shift);
			final double value = (a + (b - a) * fx) * (1 - fy) + (c + (d - c) * fx) * fy;
			result |= ((int) Math.round(value) & 0xff) << shift;
		}
		return result;
	}

	private static int channel(final int[] pixels, final int width, final int height, final int x, final int y, final int shift) {
		final int cx = Math.clamp(x, 0, width - 1);
		final int cy = Math.clamp(y, 0, height - 1);
		return (pixels[cy * width + cx] >>> shift) & 0xff;
	}

	private static double latitude(final double mercatorY) {
		return Math.toDegrees(Math.atan(Math.sinh(mercatorY / WEB_MERCATOR_HALF_WIDTH * Math.PI)));
	}

	private static byte[] png(final BufferedImage image) {
		try {
			final ByteArrayOutputStream out = new ByteArrayOutputStream();
			ImageIO.write(image, "png", out);
			return out.toByteArray();
		} catch (final IOException e) {
			throw new UncheckedIOException("Could not encode a map tile", e);
		}
	}
}
