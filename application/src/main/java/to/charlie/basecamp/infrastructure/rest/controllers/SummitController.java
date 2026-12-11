package to.charlie.basecamp.infrastructure.rest.controllers;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import to.charlie.basecamp.domain.model.dto.summit.SummitAreaRequest;
import to.charlie.basecamp.domain.model.dto.summit.SummitAreaResponse;
import to.charlie.basecamp.domain.model.dto.summit.SummitPeak;
import to.charlie.basecamp.domain.model.dto.summit.SummitWeatherResponse;
import to.charlie.basecamp.domain.service.SummitAreaService;
import to.charlie.basecamp.domain.service.SummitService;
import to.charlie.basecamp.domain.service.SummitWeatherService;

import java.util.List;

@Slf4j
@RestController
@RequiredArgsConstructor
public class SummitController {

	private final SummitService summitService;
	private final SummitWeatherService summitWeatherService;
	private final SummitAreaService summitAreaService;

	/**
	 * The summits in an area without their weather: the same ones {@link #getWeather} gives, and
	 * quicker, so the map can show them while their weather is still being fetched.
	 */
	@GetMapping("/summits")
	public ResponseEntity<List<SummitPeak>> getSummits(@RequestParam final double south,
	                                                   @RequestParam final double west,
	                                                   @RequestParam final double north,
	                                                   @RequestParam final double east) {
		log.info("GET /summits - south={} west={} north={} east={}", south, west, north, east);
		SummitService.checkArea(south, west, north, east);
		return ResponseEntity.ok(summitService.inView(south, west, north, east).stream()
						.map(summit -> new SummitPeak(summit.getOsmId(), summit.getName(), summit.getLat(), summit.getLon(),
										Math.round(summit.getElevation()), summit.isElevationEstimated()))
						.toList());
	}

	/** The summits in an area, each with the weather at its own height for the next few days. */
	@GetMapping("/summits/weather")
	public ResponseEntity<SummitWeatherResponse> getWeather(@RequestParam final double south,
	                                                        @RequestParam final double west,
	                                                        @RequestParam final double north,
	                                                        @RequestParam final double east) {
		log.info("GET /summits/weather - south={} west={} north={} east={}", south, west, north, east);
		SummitService.checkArea(south, west, north, east);
		return ResponseEntity.ok(summitWeatherService.getMap(south, west, north, east));
	}

	/** The areas whose peaks are fetched ahead of time, with how far each has got. */
	@GetMapping("/summits/areas")
	public ResponseEntity<List<SummitAreaResponse>> getAreas() {
		return ResponseEntity.ok(summitAreaService.list());
	}

	/** Adds an area whose peaks are fetched ahead of time, starting straight away. */
	@PostMapping("/summits/areas")
	public ResponseEntity<SummitAreaResponse> addArea(@RequestBody final SummitAreaRequest request) {
		log.info("POST /summits/areas - name={} south={} west={} north={} east={}",
						request.name(), request.south(), request.west(), request.north(), request.east());
		return ResponseEntity.status(HttpStatus.CREATED).body(summitAreaService.add(request));
	}

	/** Stops fetching an area ahead of time; the peaks already fetched are kept. */
	@DeleteMapping("/summits/areas/{id}")
	public ResponseEntity<Void> removeArea(@PathVariable final long id) {
		log.info("DELETE /summits/areas/{}", id);
		summitAreaService.remove(id);
		return ResponseEntity.noContent().build();
	}
}
