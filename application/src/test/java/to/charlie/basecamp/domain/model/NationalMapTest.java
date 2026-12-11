package to.charlie.basecamp.domain.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NationalMapTest {

	@Test
	void url_whenArcGisTileServer_thenRowBeforeColumn() {
		assertThat(NationalMap.USGS_TOPO.url(13, 2473, 2970))
						.isEqualTo("https://basemap.nationalmap.gov/arcgis/rest/services/USGSTopo/MapServer/tile/13/2970/2473");
	}

	@Test
	void url_whenWmts_thenZoomRowAndColumnFilledIn() {
		assertThat(NationalMap.IGN_PLAN.url(13, 4252, 2919))
						.contains("TILEMATRIX=13&TILEROW=2919&TILECOL=4252");
	}

	@Test
	void url_whenWms_thenTheTilesBoundingBox() {
		assertThat(NationalMap.NRCAN_TOPORAMA.url(0, 0, 0))
						.contains("BBOX=-20037508.34,-20037508.34,20037508.34,20037508.34");
		assertThat(NationalMap.NRCAN_TOPORAMA.url(1, 1, 0))
						.contains("BBOX=0.00,0.00,20037508.34,20037508.34");
	}

	@Test
	void fromId_whenKnown_thenThatMap() {
		assertThat(NationalMap.fromId("swisstopo")).contains(NationalMap.SWISSTOPO);
		assertThat(NationalMap.fromId("nowhere")).isEmpty();
	}
}
