package to.charlie.basecamp.infrastructure.rest.client;

import io.micrometer.observation.ObservationRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import to.charlie.basecamp.configuration.SummitProperties;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** OpenStreetMap's Overpass API, for the peaks in an area. */
@Slf4j
@Component
public class OverpassApiClient {

	private static final ParameterizedTypeReference<Map<String, Object>> RESPONSE = new ParameterizedTypeReference<>() {};

	/**
	 * How long Overpass is given to answer, which it also holds itself to. An area of mountains
	 * can take a while, and it is asked once a month at most.
	 */
	private static final int TIMEOUT_SECONDS = 60;

	/** A peak as OpenStreetMap has it, with its tags as they are: {@code ele} is free text. */
	public record Peak(long id, double lat, double lon, Map<String, String> tags) {}

	private final RestClient restClient;
	private final SummitProperties properties;

	public OverpassApiClient(final SummitProperties properties, final ObservationRegistry observationRegistry) {
		this.properties = properties;

		// Its own client, with timeouts, as the peaks are fetched while a request waits on them.
		final SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
		requestFactory.setConnectTimeout(Duration.ofSeconds(5));
		requestFactory.setReadTimeout(Duration.ofSeconds(TIMEOUT_SECONDS + 10));
		this.restClient = RestClient.builder()
						.requestFactory(requestFactory)
						.observationRegistry(observationRegistry)
						// Overpass asks that clients say what they are.
						.defaultHeader(HttpHeaders.USER_AGENT, "basecamp-summits/1.0")
						.build();
	}

	/**
	 * Every peak in the area, its edges included, from the first of the configured servers that
	 * answers. One that is busy, fails or sends anything but JSON passes the query to the next.
	 *
	 * @throws RestClientException from the last server, when none of them answered
	 */
	public List<Peak> getPeaks(final double south, final double west, final double north, final double east) {
		final String query = String.format(Locale.ROOT,
						"[out:json][timeout:%d];node[\"natural\"=\"peak\"](%.5f,%.5f,%.5f,%.5f);out body;",
						TIMEOUT_SECONDS, south, west, north, east);
		final MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("data", query);

		RestClientException failure = new RestClientException("No Overpass servers configured");
		for (final String url : properties.getOverpassUrls()) {
			try {
				return peaks(restClient.post()
								.uri(url)
								.contentType(MediaType.APPLICATION_FORM_URLENCODED)
								.body(form)
								.retrieve()
								.body(RESPONSE));
			} catch (final RestClientException e) {
				log.warn("Overpass server {} could not answer: {}", url, e.getMessage());
				failure = e;
			}
		}
		throw failure;
	}

	@SuppressWarnings("unchecked")
	private static List<Peak> peaks(final Map<String, Object> body) {
		// A query that runs out of time or memory still answers 200, with whatever it had found
		// so far and a remark saying so. Kept, that would hide the rest of the area's peaks for
		// as long as the tiles are.
		if (body != null && body.get("remark") instanceof String remark && remark.contains("error")) {
			throw new RestClientException("Overpass query failed: " + remark);
		}
		final Object elements = body == null ? null : body.get("elements");
		if (!(elements instanceof List<?> list)) {
			throw new RestClientException("Overpass answered without any elements");
		}
		return list.stream()
						.filter(Map.class::isInstance)
						.map(element -> (Map<String, Object>) element)
						.filter(element -> "node".equals(element.get("type")))
						.filter(element -> element.get("lat") instanceof Number && element.get("lon") instanceof Number)
						.map(element -> new Peak(
										((Number) element.get("id")).longValue(),
										((Number) element.get("lat")).doubleValue(),
										((Number) element.get("lon")).doubleValue(),
										element.get("tags") instanceof Map<?, ?> tags ? (Map<String, String>) tags : Map.of()))
						.toList();
	}
}
