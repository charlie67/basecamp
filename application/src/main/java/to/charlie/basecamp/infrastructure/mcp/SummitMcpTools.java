package to.charlie.basecamp.infrastructure.mcp;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.domain.model.dto.summit.SummitWeather;
import to.charlie.basecamp.domain.model.dto.summit.SummitWeatherResponse;
import to.charlie.basecamp.domain.service.SummitService;
import to.charlie.basecamp.domain.service.SummitWeatherService;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The summits layer as MCP tools: the peaks in an area, and the weather at each one's own height.
 * They give what the map's summits layer shows, from the same services, laid out for a model to
 * read: one entry per hour, at the area's local time, rather than the map's parallel lists.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SummitMcpTools {

	/** How many summits' weather is given when none are asked for by id. */
	static final int DEFAULT_MAX_SUMMITS = 5;

	/** How many hours of weather each summit gets unless asked for more or fewer. */
	static final int DEFAULT_HOURS = 48;

	private final SummitService summitService;
	private final SummitWeatherService summitWeatherService;

	/** A summit without its weather. */
	public record Summit(long id, String name, double latitude, double longitude, long elevationM,
	                     boolean elevationEstimated) {}

	public record SummitList(int count, List<Summit> summits) {}

	/**
	 * One hour of a summit's weather. Any value is null for an hour the forecast had nothing for.
	 *
	 * @param time the start of the hour, at the area's local time with its offset from UTC
	 */
	public record Hour(String time, Double temperatureC, Double feelsLikeC, Double windSpeedKmh, Double humidityPct,
	                   Double precipitationMm, Boolean inCloud, Double cloudBaseM, Boolean cloudBaseLower,
	                   Double cloudTopBelowM, Boolean cloudFromRain) {}

	/**
	 * @param modelGroundM the average height of the forecast's grid square; a summit far above it
	 *                     is a hill the forecast is too coarse to see, so take its weather loosely
	 * @param hourly       empty when there is no weather for the summit at all
	 */
	public record SummitForecast(long id, String name, double latitude, double longitude, long elevationM,
	                             boolean elevationEstimated, Double modelGroundM, List<Hour> hourly) {}

	/**
	 * @param stale            whether fresh weather could not be had, so some is older, cached
	 *                         weather, as old as {@code fetchedAt}
	 * @param summitsInArea    how many summits the area shows, of which {@code summits} is a part
	 *                         when there are more than were asked for
	 * @param unavailable      how many of the summits in the area have no weather at all
	 */
	public record SummitWeatherReport(String model, Instant fetchedAt, boolean stale, int utcOffsetSeconds,
	                                  int summitsInArea, int unavailable, List<SummitForecast> summits) {}

	@McpTool(name = "list_summits",
					title = "List summits",
					description = """
									Lists the mountain and hill summits (OpenStreetMap peaks) inside a bounding box, highest \
									first, each with its id, name, position and height in metres. A large box shows only the \
									highest peak in each part of it, at most 50 in all, so zoom in (use a smaller box) to see \
									lesser peaks. A box of more than a few degrees each way is refused as too large. The ids \
									can be passed to get_summit_weather.""",
					annotations = @McpTool.McpAnnotations(title = "List summits", readOnlyHint = true,
									destructiveHint = false, idempotentHint = true, openWorldHint = true))
	public SummitList listSummits(
					@McpToolParam(description = "Southern edge of the box, degrees latitude (-90 to 90)") final double south,
					@McpToolParam(description = "Western edge of the box, degrees longitude (-180 to 180)") final double west,
					@McpToolParam(description = "Northern edge of the box, degrees latitude; greater than south") final double north,
					@McpToolParam(description = "Eastern edge of the box, degrees longitude; greater than west") final double east) {
		log.info("MCP list_summits - south={} west={} north={} east={}", south, west, north, east);
		final List<Summit> summits = call(() -> {
			SummitService.checkArea(south, west, north, east);
			return summitService.inView(south, west, north, east);
		}).stream()
						.map(summit -> new Summit(summit.getOsmId(), summit.getName(), summit.getLat(), summit.getLon(),
										Math.round(summit.getElevation()), summit.isElevationEstimated()))
						.toList();
		return new SummitList(summits.size(), summits);
	}

	@McpTool(name = "get_summit_weather",
					title = "Get summit weather",
					description = """
									Gives the hour-by-hour mountain weather forecast at the height of each summit inside a \
									bounding box, for the next few days: temperature and how cold it feels with the wind chill \
									(°C), wind speed (km/h), humidity (%), rain (mm over the hour), whether the summit is in \
									the cloud, and the height of the cloud base. Times are the area's local time. Pass \
									summitIds from list_summits, with the same box, to get particular summits; otherwise the \
									highest maxSummits in the box are given. The box is subject to the same limits as \
									list_summits.""",
					annotations = @McpTool.McpAnnotations(title = "Get summit weather", readOnlyHint = true,
									destructiveHint = false, idempotentHint = true, openWorldHint = true))
	public SummitWeatherReport getSummitWeather(
					@McpToolParam(description = "Southern edge of the box, degrees latitude (-90 to 90)") final double south,
					@McpToolParam(description = "Western edge of the box, degrees longitude (-180 to 180)") final double west,
					@McpToolParam(description = "Northern edge of the box, degrees latitude; greater than south") final double north,
					@McpToolParam(description = "Eastern edge of the box, degrees longitude; greater than west") final double east,
					@McpToolParam(required = false, description = "Only these summits, by the ids list_summits gives") final List<Long> summitIds,
					@McpToolParam(required = false, description = "With no summitIds, how many of the highest summits to give; default 5, at most 50") final Integer maxSummits,
					@McpToolParam(required = false, description = "How many hours of forecast to give for each summit, from the current hour; default 48") final Integer hours) {
		log.info("MCP get_summit_weather - south={} west={} north={} east={} summitIds={} maxSummits={} hours={}",
						south, west, north, east, summitIds, maxSummits, hours);
		if (hours != null && hours < 1) {
			throw new IllegalArgumentException("hours must be at least 1");
		}
		if (maxSummits != null && maxSummits < 1) {
			throw new IllegalArgumentException("maxSummits must be at least 1");
		}
		final SummitWeatherResponse response = call(() -> {
			SummitService.checkArea(south, west, north, east);
			return summitWeatherService.getMap(south, west, north, east);
		});

		final List<SummitWeather> chosen;
		if (summitIds != null && !summitIds.isEmpty()) {
			final Set<Long> wanted = new HashSet<>(summitIds);
			chosen = response.summits().stream().filter(summit -> wanted.contains(summit.id())).toList();
			if (chosen.isEmpty()) {
				throw new IllegalArgumentException("None of those summits is in the box: call list_summits with the "
								+ "same box for the ids it shows, or use a smaller box around the summits");
			}
		} else {
			chosen = response.summits().stream().limit(maxSummits == null ? DEFAULT_MAX_SUMMITS : maxSummits).toList();
		}

		final int hourCount = Math.min(hours == null ? DEFAULT_HOURS : hours, response.times().size());
		final ZoneOffset offset = ZoneOffset.ofTotalSeconds(response.utcOffsetSeconds());
		final List<SummitForecast> forecasts = chosen.stream()
						.map(summit -> new SummitForecast(summit.id(), summit.name(), summit.lat(), summit.lon(),
										Math.round(summit.elevation()), summit.elevationEstimated(), summit.modelGround(),
										hourly(summit, response.times(), hourCount, offset)))
						.toList();
		return new SummitWeatherReport(response.model(), response.fetchedAt(), response.stale(),
						response.utcOffsetSeconds(), response.summits().size(), response.unavailable(), forecasts);
	}

	private static List<Hour> hourly(final SummitWeather summit, final List<Long> times, final int hourCount,
	                                 final ZoneOffset offset) {
		// A summit with no weather has every list empty.
		if (summit.temperature().isEmpty()) {
			return List.of();
		}
		final List<Hour> hourly = new ArrayList<>(hourCount);
		for (int i = 0; i < hourCount; i++) {
			hourly.add(new Hour(
							OffsetDateTime.ofInstant(Instant.ofEpochSecond(times.get(i)), offset).toString(),
							at(summit.temperature(), i),
							at(summit.feelsLike(), i),
							at(summit.windSpeed(), i),
							at(summit.humidity(), i),
							at(summit.precipitation(), i),
							at(summit.inCloud(), i),
							at(summit.cloudBase(), i),
							at(summit.cloudBaseLower(), i),
							at(summit.cloudTopBelow(), i),
							at(summit.cloudFromRain(), i)));
		}
		return hourly;
	}

	private static <T> T at(final List<T> values, final int index) {
		return index < values.size() ? values.get(index) : null;
	}

	/**
	 * Runs a call into the summit services, turning the HTTP errors they raise for the REST API
	 * into errors that read as plain sentences in the tool's result. The cause is left off, as
	 * the tool's result would carry its message too, status code and all.
	 */
	private static <T> T call(final Supplier<T> supplier) {
		try {
			return supplier.get();
		} catch (final ResponseStatusException e) {
			log.info("MCP tool call failed: {}", e.getMessage());
			throw new IllegalStateException(e.getReason() != null ? e.getReason() : e.getMessage());
		}
	}
}
