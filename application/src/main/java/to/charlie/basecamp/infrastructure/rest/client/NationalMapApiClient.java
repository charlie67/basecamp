package to.charlie.basecamp.infrastructure.rest.client;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.domain.model.NationalMap;

import java.net.URI;
import java.time.Duration;

@Component
public class NationalMapApiClient {

	private final RestClient restClient;

	public NationalMapApiClient(final ObservationRegistry observationRegistry) {
		// Its own client, with timeouts, so a slow agency server cannot hold a tile request for ever.
		final SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
		requestFactory.setConnectTimeout(Duration.ofSeconds(5));
		requestFactory.setReadTimeout(Duration.ofSeconds(20));
		this.restClient = RestClient.builder()
						.requestFactory(requestFactory)
						.observationRegistry(observationRegistry)
						// Public tile servers, OpenTopoMap's in particular, ask that clients say what they are.
						// NSW's firewall drops a bare name, so it is in the usual compatible form.
						.defaultHeader(HttpHeaders.USER_AGENT, "Mozilla/5.0 (compatible; basecamp-tiles/1.0)")
						.build();
	}

	public ResponseEntity<byte[]> getTile(final String map, final int z, final int x, final int y) {

		final NationalMap nationalMap = NationalMap.fromId(map)
						.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No national map " + map));

		return restClient.get()
						.uri(URI.create(nationalMap.url(z, x, y)))
						.retrieve()
						.toEntity(byte[].class);
	}
}
