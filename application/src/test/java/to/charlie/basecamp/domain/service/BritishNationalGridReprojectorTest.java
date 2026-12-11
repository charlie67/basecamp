package to.charlie.basecamp.domain.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClientException;
import to.charlie.basecamp.domain.model.ProviderEnum;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BritishNationalGridReprojectorTest {

	private static final double HALF_WIDTH = 20037508.342789244;

	// Scafell Pike, and where the frontend's proj4, with the same definition, puts it on the grid.
	private static final double LON = -3.211;
	private static final double LAT = 54.454;
	private static final double EASTING = 321583.13;
	private static final double NORTHING = 507187.63;

	@Test
	void level_whenAboutZoom7OverBritain_thenTheCoarsest() {
		// Zoom 7 at 54°N is about 720 m a pixel.
		assertThat(BritishNationalGridReprojector.level(720, 13)).isZero();
	}

	@Test
	void level_whenAboutZoom18OverBritain_thenLevel11() {
		assertThat(BritishNationalGridReprojector.level(0.35, 13)).isEqualTo(11);
	}

	@Test
	void level_whenFinerThanTheMapGoes_thenItsDeepestLevel() {
		assertThat(BritishNationalGridReprojector.level(0.35, 9)).isEqualTo(9);
	}

	@Test
	void sample_whenBetweenPixels_thenBlended() {
		final int[] pixels = {0xff000000, 0xffffffff};
		assertThat(BritishNationalGridReprojector.sample(pixels, 2, 1, 0.5, 0) & 0xff).isEqualTo(128);
		assertThat(BritishNationalGridReprojector.sample(pixels, 2, 1, 0, 0)).isEqualTo(0xff000000);
	}

	@Test
	void tile_whenAMarkOnTheGrid_thenItLandsWhereThePlaceIsOnWebMercator() throws IOException {
		final int z = 17;
		// About 0.69 m a pixel here, so level 10, 0.875 m a pixel.
		final int level = 10;
		final double resolution = BritishNationalGridReprojector.RESOLUTIONS[level];
		final double markX = (EASTING - BritishNationalGridReprojector.ORIGIN_EASTING) / resolution;
		final double markY = (BritishNationalGridReprojector.ORIGIN_NORTHING - NORTHING) / resolution;

		final MapTileService tiles = mock(MapTileService.class);
		when(tiles.getMapTile(eq(ProviderEnum.OS_MAPS), eq("Outdoor_27700"), eq(level), anyInt(), anyInt()))
						.thenAnswer(call -> {
							final int column = call.getArgument(3);
							final int row = call.getArgument(4);
							return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
											.body(markedTile(markX - column * 256, markY - row * 256));
						});

		final double mercatorX = Math.toRadians(LON) * HALF_WIDTH / Math.PI;
		final double mercatorY = Math.log(Math.tan(Math.PI / 4 + Math.toRadians(LAT) / 2)) * HALF_WIDTH / Math.PI;
		final double span = 2 * HALF_WIDTH / (1 << z);
		final int x = (int) ((mercatorX + HALF_WIDTH) / span);
		final int y = (int) ((HALF_WIDTH - mercatorY) / span);
		final int px = (int) ((mercatorX + HALF_WIDTH - x * span) / span * 256);
		final int py = (int) ((HALF_WIDTH - mercatorY - y * span) / span * 256);

		final BufferedImage tile = ImageIO.read(new ByteArrayInputStream(
						new BritishNationalGridReprojector(tiles).tile("Outdoor_27700", 13, z, x, y)));

		assertThat(tile.getWidth()).isEqualTo(256);
		final Color mark = new Color(tile.getRGB(px, py));
		assertThat(mark.getRed()).isGreaterThan(200);
		assertThat(mark.getGreen()).isLessThan(80);
		// Well clear of the mark, plain white.
		final Color clear = new Color(tile.getRGB((px + 64) % 256, (py + 64) % 256));
		assertThat(clear.getGreen()).isGreaterThan(240);
		// A Web Mercator tile spans at most a couple of grid tiles each way.
		verify(tiles, atMost(4)).getMapTile(eq(ProviderEnum.OS_MAPS), eq("Outdoor_27700"), anyInt(), anyInt(), anyInt());
	}

	@Test
	void tile_whenOsRefusesATile_thenFails() {
		final MapTileService tiles = mock(MapTileService.class);
		when(tiles.getMapTile(eq(ProviderEnum.OS_MAPS), eq("Outdoor_27700"), anyInt(), anyInt(), anyInt()))
						.thenReturn(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());

		assertThatThrownBy(() -> new BritishNationalGridReprojector(tiles).tile("Outdoor_27700", 13, 14, 8045, 5225))
						.isInstanceOf(RestClientException.class);
	}

	/** A white tile with a red spot, 4 px across, centred on the given pixel (which may be off the tile). */
	private static byte[] markedTile(final double centreX, final double centreY) {
		final BufferedImage image = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
		for (int x = 0; x < 256; x++) {
			for (int y = 0; y < 256; y++) {
				final boolean marked = Math.hypot(x + 0.5 - centreX, y + 0.5 - centreY) <= 4;
				image.setRGB(x, y, marked ? 0xff0000 : 0xffffff);
			}
		}
		try {
			final ByteArrayOutputStream out = new ByteArrayOutputStream();
			ImageIO.write(image, "png", out);
			return out.toByteArray();
		} catch (final IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
