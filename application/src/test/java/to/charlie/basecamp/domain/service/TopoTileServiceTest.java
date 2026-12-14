package to.charlie.basecamp.domain.service;

import org.junit.jupiter.api.Test;
import to.charlie.basecamp.domain.model.ProviderEnum;
import to.charlie.basecamp.domain.service.TopoTileService.Source;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class TopoTileServiceTest {

	private static List<String> maps(final Set<String> regions, final int z) {
		return TopoTileService.sources(regions, z).stream().map(Source::map).toList();
	}

	@Test
	void sources_whenInGreatBritain_thenOsOutdoorThenMapboxOutdoors() {
		assertThat(maps(Set.of("GB"), 14)).containsExactly("Outdoor_3857", "outdoors-v12");
		assertThat(TopoTileService.sources(Set.of("GB"), 14).getFirst().provider()).isEqualTo(ProviderEnum.OS_MAPS);
	}

	@Test
	void sources_whenZoomedOut_thenMapboxOutdoorsOnly() {
		assertThat(maps(Set.of("US"), 7)).containsExactly("outdoors-v12");
		assertThat(maps(Set.of("US"), 8)).containsExactly("usgs-topo", "outdoors-v12");
	}

	@Test
	void sources_whenPastANationalMapsDeepestZoom_thenStillThatMap() {
		assertThat(maps(Set.of("US"), 18)).containsExactly("usgs-topo", "outdoors-v12");
		assertThat(maps(Set.of("US"), 19)).containsExactly("usgs-topo", "outdoors-v12");
	}

	@Test
	void sources_whenGreatBritainAtTheDeepestZoom_thenOsOutdoorsOwnTiles() {
		// The 3D view asks for zoom 19 at its closest, and OS has real tiles there.
		final Source os = TopoTileService.sources(Set.of("GB"), 19).getFirst();
		assertThat(os.map()).isEqualTo("Outdoor_3857");
		assertThat(os.maxZoom()).isGreaterThanOrEqualTo(19);
	}

	@Test
	void sources_whenInNewSouthWales_thenTheStateMapBeforeTheNationalOne() {
		assertThat(maps(Set.of("AU-NSW", "AU"), 10)).containsExactly("nsw-topo", "ga-topo", "outdoors-v12");
	}

	@Test
	void sources_whenAustraliaPastZoom12_thenMapboxOutdoorsRatherThanEnlarging() {
		assertThat(maps(Set.of("AU"), 12)).containsExactly("ga-topo", "outdoors-v12");
		assertThat(maps(Set.of("AU"), 13)).containsExactly("outdoors-v12");
	}

	@Test
	void sources_whenNoNationalMap_thenMapboxOutdoors() {
		assertThat(maps(Set.of(), 14)).containsExactly("outdoors-v12");
	}

	@Test
	void sources_whenNoNationalMap_thenMapboxsTileOneZoomUp() {
		final Source mapbox = TopoTileService.sources(Set.of(), 14).getFirst();
		assertThat(mapbox.provider()).isEqualTo(ProviderEnum.MAP_BOX);
		// Each of our tiles is a quarter of one of Mapbox's 512px tiles, down to our deepest zoom.
		assertThat(mapbox.sourceZoom(14)).isEqualTo(13);
		assertThat(mapbox.sourceZoom(TopoTileService.MAX_ZOOM)).isEqualTo(TopoTileService.MAX_ZOOM - 1);
		assertThat(mapbox.sourceZoom(0)).isZero();
	}

	@Test
	void sourceZoom_whenPastANationalMapsDeepestZoom_thenItsDeepest() {
		final Source usgs = TopoTileService.sources(Set.of("US"), 18).getFirst();
		assertThat(usgs.sourceZoom(14)).isEqualTo(14);
		assertThat(usgs.sourceZoom(18)).isEqualTo(16);
	}

	@Test
	void enlarge_whenAHighResolutionTileOneZoomUp_thenTheQuarterAtFullResolution() throws IOException {
		// Mapbox's 512px tiles at @2x: 1024px.
		final BufferedImage parent = new BufferedImage(1024, 1024, BufferedImage.TYPE_INT_RGB);
		for (int px = 0; px < 1024; px++) {
			for (int py = 0; py < 1024; py++) {
				parent.setRGB(px, py, new Color(px / 512 * 200, py / 512 * 200, 100).getRGB());
			}
		}
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(parent, "png", out);

		// One zoom down, an odd x and even y is the top right quarter.
		final BufferedImage tile = ImageIO.read(new ByteArrayInputStream(
						TopoTileService.enlarge(out.toByteArray(), 1, 2 * 9 + 1, 2 * 4)));

		assertThat(tile.getWidth()).isEqualTo(512);
		assertThat(tile.getHeight()).isEqualTo(512);
		final Color middle = new Color(tile.getRGB(256, 256));
		assertThat(middle.getRed()).isEqualTo(200);
		assertThat(middle.getGreen()).isZero();
	}

	@Test
	void centre_whenTheWholeWorld_thenTheEquatorAndMeridian() {
		assertThat(TopoTileService.centreLon(0, 0)).isEqualTo(0.0);
		assertThat(TopoTileService.centreLat(0, 0)).isCloseTo(0.0, within(1e-9));
	}

	@Test
	void centre_whenAZoom13Tile_thenInsideIt() {
		// The tile over Scafell Pike.
		assertThat(TopoTileService.centreLon(13, 4022)).isCloseTo(-3.21, within(0.03));
		assertThat(TopoTileService.centreLat(13, 2612)).isCloseTo(54.45, within(0.03));
	}

	@Test
	void enlarge_whenTwoZoomsDeeper_thenTheMatchingQuarterOfAQuarter() throws IOException {
		final BufferedImage parent = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
		for (int px = 0; px < 256; px++) {
			for (int py = 0; py < 256; py++) {
				// Each 64px block its own colour, from its column and row.
				parent.setRGB(px, py, new Color(px / 64 * 60, py / 64 * 60, 100).getRGB());
			}
		}
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(parent, "png", out);

		// Two zooms down, x = 4n + 3 and y = 4m + 1 is the block in column 3, row 1.
		final BufferedImage tile = ImageIO.read(new ByteArrayInputStream(
						TopoTileService.enlarge(out.toByteArray(), 2, 4 * 17 + 3, 4 * 5 + 1)));

		assertThat(tile.getWidth()).isEqualTo(256);
		assertThat(tile.getHeight()).isEqualTo(256);
		final Color middle = new Color(tile.getRGB(128, 128));
		assertThat(middle.getRed()).isEqualTo(180);
		assertThat(middle.getGreen()).isEqualTo(60);
	}
}
