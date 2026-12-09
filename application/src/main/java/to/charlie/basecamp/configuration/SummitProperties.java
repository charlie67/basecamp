package to.charlie.basecamp.configuration;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

/**
 * The summits layer: peaks from OpenStreetMap, each with the weather at its own height. Like
 * Open-Meteo, Overpass is keyless, so the defaults are the public endpoints.
 */
@Configuration
@ConfigurationProperties(prefix = "summits")
@Getter
@Setter
public class SummitProperties {

	/**
	 * OpenStreetMap's query API, which the peaks come from, tried in this order. The public
	 * servers are often at capacity, or answer with an error page, so each is a fallback for
	 * the one before.
	 */
	private List<String> overpassUrls = List.of(
					"https://overpass-api.de/api/interpreter",
					"https://overpass.private.coffee/api/interpreter",
					"https://overpass.kumi.systems/api/interpreter");

	/**
	 * How long the peaks fetched for an area are kept before they are asked for again. Peaks are
	 * added to OpenStreetMap now and then, but nothing on a hill changes from one day to the next.
	 */
	private Duration peaksTtl = Duration.ofDays(30);

	/**
	 * The most half-degree tiles of peaks one view may take in. Past this the layer asks for the
	 * map to be zoomed in, rather than have Overpass send every peak in a country.
	 */
	private int maxTiles = 64;

	/**
	 * How far each way, in degrees, one preloading query to Overpass takes in. Small enough that a
	 * crowded range such as the Alps still comes back inside Overpass's time limit.
	 */
	private double preloadBlockDegrees = 2;

	/** How long preloading waits between queries, so as not to crowd the public servers. */
	private Duration preloadPause = Duration.ofSeconds(20);

	/** How often a failed preloading query is tried again, each wait twice the last, before it is left for the next run. */
	private int preloadAttempts = 3;

	/** How often the areas added on the site are checked for peaks missing or past {@link #peaksTtl}. */
	private Duration preloadInterval = Duration.ofDays(1);

	/**
	 * The most half-degree tiles an area added on the site may take in: about 15° by 15°, which
	 * takes the best part of a day to fetch at {@link #preloadPause} between queries.
	 */
	private int maxPreloadTiles = 900;

	/** The most summits one view shows; zoomed out, the highest in each part of it stand for the rest. */
	private int maxSummits = 50;

	/**
	 * The one weather model the summits are forecast with. The Met Office's: its 2km UK model
	 * sees the hills themselves, and it carries on with its global one everywhere else.
	 */
	private String model = "ukmo_seamless";

	/** How many days are forecast, today included. */
	private int forecastDays = 4;

	/**
	 * How long a summit's weather is served from the cache without asking for it again. Each
	 * summit costs nearly three calls against Open-Meteo's allowance, with all the heights its
	 * weather is read at.
	 */
	private Duration weatherCacheTtl = Duration.ofHours(2);

	/**
	 * How old cached weather can be and still be shown when asking for it again fails. A forecast
	 * a day old still says a good deal about the days after; older than this it says too little,
	 * and the view fails rather than show it.
	 */
	private Duration weatherFallbackMaxAge = Duration.ofHours(24);
}
