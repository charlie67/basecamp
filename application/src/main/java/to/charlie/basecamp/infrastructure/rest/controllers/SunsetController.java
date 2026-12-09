package to.charlie.basecamp.infrastructure.rest.controllers;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.domain.model.SunEvent;
import to.charlie.basecamp.domain.model.dto.sunset.SunsetForecastResponse;
import to.charlie.basecamp.domain.model.dto.sunset.SunsetMapResponse;
import to.charlie.basecamp.domain.service.SunsetMapService;
import to.charlie.basecamp.domain.service.SunsetService;

import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Slf4j
@RestController
@RequiredArgsConstructor
public class SunsetController {

	// The sunset and the sunrise are the same two endpoints under either name.
	private static final String EVENT = "/{event:sunset|sunrise}";

	/**
	 * The first day Open-Meteo keeps past forecasts for. Each model's own history starts later,
	 * and a model asked about a day before then just has nothing for it.
	 */
	static final LocalDate HISTORY_START = LocalDate.of(2016, 1, 1);

	private final SunsetService sunsetService;
	private final SunsetMapService sunsetMapService;

	/**
	 * The next few days' forecast at a point, or with {@code date}, how that one past day would
	 * have scored, from what the models forecast for it at the time.
	 */
	@GetMapping(EVENT)
	public ResponseEntity<SunsetForecastResponse> getForecast(@PathVariable final String event,
	                                                          @RequestParam final double lat,
	                                                          @RequestParam final double lon,
	                                                          @RequestParam(required = false)
	                                                          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
	                                                          final LocalDate date) {
		log.info("GET /{} - lat={} lon={} date={}", event, lat, lon, date);
		// Written so that NaN fails too, which a plain range check would let through.
		if (!(Math.abs(lat) <= 90) || !(Math.abs(lon) <= 180)) {
			throw new ResponseStatusException(BAD_REQUEST, "lat must be within ±90 and lon within ±180");
		}
		if (date == null) {
			return ResponseEntity.ok(sunsetService.getForecast(event(event), lat, lon));
		}
		return ResponseEntity.ok(sunsetService.getPast(event(event), lat, lon, checkPast(date)));
	}

	/**
	 * Scores across a whole area at once, for colouring the map with: for the next few days, or
	 * with {@code date}, for that one past day.
	 */
	@GetMapping(EVENT + "/map")
	public ResponseEntity<SunsetMapResponse> getMap(@PathVariable final String event,
	                                                @RequestParam final double south,
	                                                @RequestParam final double west,
	                                                @RequestParam final double north,
	                                                @RequestParam final double east,
	                                                @RequestParam(required = false)
	                                                @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
	                                                final LocalDate date) {
		log.info("GET /{}/map - south={} west={} north={} east={} date={}", event, south, west, north, east, date);
		// Written so that NaN fails too, as above.
		if (!(Math.abs(south) <= 90) || !(Math.abs(north) <= 90) || !(Math.abs(west) <= 180) || !(Math.abs(east) <= 180)
						|| !(south < north) || !(west < east)) {
			throw new ResponseStatusException(BAD_REQUEST,
							"south and north must be within ±90, west and east within ±180, and each pair in order");
		}

		if (date == null) {
			return ResponseEntity.ok(sunsetMapService.getMap(event(event), south, west, north, east));
		}
		return ResponseEntity.ok(sunsetMapService.getPastMap(event(event), south, west, north, east, checkPast(date)));
	}

	/**
	 * A past day can be from {@link #HISTORY_START} to yesterday by UTC. Its weather is cached
	 * for good, so a day still under way somewhere, whose weather is partly forecast, must not be.
	 */
	private static LocalDate checkPast(final LocalDate date) {
		final LocalDate latest = LocalDate.now(ZoneOffset.UTC).minusDays(1);
		if (date.isBefore(HISTORY_START) || date.isAfter(latest)) {
			throw new ResponseStatusException(BAD_REQUEST, "date must be from " + HISTORY_START + " to " + latest);
		}
		return date;
	}

	private static SunEvent event(final String name) {
		return SunEvent.of(name).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
	}
}
