package to.charlie.basecamp.domain.model;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * National mapping agencies' topographic maps that are free to use and need no key or account,
 * each served as Web Mercator tiles. {@link #getId()} is the map name in the tile URL and the S3
 * cache key, and {@link #getMaxZoom()} the deepest zoom the server has tiles for.
 */
public enum NationalMap {

	USGS_TOPO("usgs-topo", 16,
					"https://basemap.nationalmap.gov/arcgis/rest/services/USGSTopo/MapServer/tile/{z}/{y}/{x}"),
	SWISSTOPO("swisstopo", 19,
					"https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.pixelkarte-farbe/default/current/3857/{z}/{x}/{y}.jpeg"),
	KARTVERKET_TOPO("kartverket-topo", 18,
					"https://cache.kartverket.no/v1/wmts/1.0.0/topo/default/webmercator/{z}/{y}/{x}.png"),
	BKG_TOPPLUS("bkg-topplus", 18,
					"https://sgx.geodatenzentrum.de/wmts_topplus_open/tile/1.0.0/web/default/WEBMERCATOR/{z}/{y}/{x}.png"),
	IGN_PLAN("ign-plan", 19,
					"https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=GEOGRAPHICALGRIDSYSTEMS.PLANIGNV2"
									+ "&STYLE=normal&TILEMATRIXSET=PM&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}&FORMAT=image/png"),
	IGN_ES_MTN("ign-es-mtn", 20,
					"https://www.ign.es/wmts/mapa-raster?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=MTN&STYLE=default"
									+ "&TILEMATRIXSET=GoogleMapsCompatible&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}&FORMAT=image/jpeg"),
	GSI_STD("gsi-std", 18,
					"https://cyberjapandata.gsi.go.jp/xyz/std/{z}/{x}/{y}.png"),
	// Toporama is only published as WMS, so each tile is asked for by its bounding box.
	NRCAN_TOPORAMA("nrcan-toporama", 17,
					"https://maps.geogratis.gc.ca/wms/toporama_en?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=WMS-Toporama"
									+ "&STYLES=&CRS=EPSG:3857&BBOX={bbox}&WIDTH=256&HEIGHT=256&FORMAT=image/png"),
	NSW_TOPO("nsw-topo", 16,
					"https://maps.six.nsw.gov.au/arcgis/rest/services/public/NSW_Topo_Map/MapServer/tile/{z}/{y}/{x}"),
	TASMAP_TOPO("tasmap-topo", 18,
					"https://services.thelist.tas.gov.au/arcgis/rest/services/Basemaps/Topographic/MapServer/tile/{z}/{y}/{x}"),
	// Geoscience Australia's 1:250k national map, cached to zoom 12 only.
	GA_TOPO("ga-topo", 12,
					"https://services.ga.gov.au/gis/rest/services/Topographic_Base_Map/MapServer/tile/{z}/{y}/{x}"),
	// Not a national map, but free worldwide and the one that fills in everywhere else.
	OPENTOPOMAP("opentopomap", 17,
					"https://tile.opentopomap.org/{z}/{x}/{y}.png");

	/** Half the width of the Web Mercator world, in metres. */
	private static final double WEB_MERCATOR_HALF_WIDTH = 20037508.342789244;

	private final String id;
	private final int maxZoom;
	private final String urlTemplate;

	NationalMap(final String id, final int maxZoom, final String urlTemplate) {
		this.id = id;
		this.maxZoom = maxZoom;
		this.urlTemplate = urlTemplate;
	}

	public String getId() {
		return id;
	}

	public int getMaxZoom() {
		return maxZoom;
	}

	public static Optional<NationalMap> fromId(final String id) {
		return Arrays.stream(values()).filter(map -> map.id.equals(id)).findFirst();
	}

	/** The provider's URL for one tile. */
	public String url(final int z, final int x, final int y) {
		return urlTemplate
						.replace("{z}", Integer.toString(z))
						.replace("{x}", Integer.toString(x))
						.replace("{y}", Integer.toString(y))
						.replace("{bbox}", bbox(z, x, y));
	}

	/** A tile's extent in EPSG:3857 metres, as WMS wants it: minX,minY,maxX,maxY. */
	static String bbox(final int z, final int x, final int y) {
		final double size = 2 * WEB_MERCATOR_HALF_WIDTH / (1L << z);
		final double minX = -WEB_MERCATOR_HALF_WIDTH + x * size;
		final double maxY = WEB_MERCATOR_HALF_WIDTH - y * size;
		return String.format(Locale.ROOT, "%.2f,%.2f,%.2f,%.2f", minX, maxY - size, minX + size, maxY);
	}
}
