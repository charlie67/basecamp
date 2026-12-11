package to.charlie.basecamp.configuration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import to.charlie.basecamp.domain.model.ProviderEnum;
import to.charlie.basecamp.domain.service.MapTileService;
import to.charlie.basecamp.domain.service.TopoTileService;
import to.charlie.basecamp.infrastructure.rest.controllers.MapTileController;

import java.time.Instant;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Covers the one asymmetry in the filter chain: tiles accept the access token as a query
 * parameter (Leaflet loads them as {@code <img>} and cannot set a header), and nothing else does.
 * Also covers how an MCP client is told where to sign in.
 */
@WebMvcTest(controllers = MapTileController.class)
@Import({SecurityConfig.class, McpProperties.class})
@TestPropertySource(properties = {
				"authentik.enabled=true",
				"spring.security.oauth2.resourceserver.jwt.issuer-uri=" + SecurityConfigTest.ISSUER,
				"mcp.public-url=https://basecamp.example.com/api/",
})
class SecurityConfigTest {

	static final String ISSUER = "http://localhost:9000/application/o/basecamp/";
	private static final String METADATA = "https://basecamp.example.com/api/.well-known/oauth-protected-resource/mcp";
	private static final String TILE = "/tiles/MAP_BOX/satellite-v9/7/62/40.png";
	private static final String TOKEN = "a.valid.token";

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private JwtDecoder jwtDecoder;

	@MockitoBean
	private MapTileService mapTileService;

	@MockitoBean
	private TopoTileService topoTileService;

	@BeforeEach
	void stubTokenAndTile() {
		when(jwtDecoder.decode(TOKEN)).thenReturn(Jwt.withTokenValue(TOKEN)
						.header("alg", "RS256")
						.subject("charlie")
						.issuedAt(Instant.now())
						.expiresAt(Instant.now().plusSeconds(300))
						.build());
		when(jwtDecoder.decode("not.a.token")).thenThrow(new BadJwtException("invalid signature"));

		when(mapTileService.getMapTile(any(ProviderEnum.class), anyString(), anyInt(), anyInt(), anyInt()))
						.thenReturn(ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(new byte[]{1, 2, 3}));
	}

	@Test
	void securityFilterChain_whenTileRequestHasNoToken_thenReturnsUnauthorized() throws Exception {
		mockMvc.perform(get(TILE)).andExpect(status().isUnauthorized());
	}

	@Test
	void securityFilterChain_whenTileTokenInQueryParameter_thenServesTile() throws Exception {
		mockMvc.perform(get(TILE).param("access_token", TOKEN)).andExpect(status().isOk());
	}

	@Test
	void securityFilterChain_whenTileTokenInAuthorizationHeader_thenServesTile() throws Exception {
		mockMvc.perform(get(TILE).header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN))
						.andExpect(status().isOk());
	}

	@Test
	void securityFilterChain_whenTileTokenIsInvalid_thenReturnsUnauthorized() throws Exception {
		mockMvc.perform(get(TILE).param("access_token", "not.a.token")).andExpect(status().isUnauthorized());
	}

	/** The scraper reaches the backend's own port from the Docker network, so it needs no token. */
	@Test
	void securityFilterChain_whenPrometheusScrapedDirectly_thenNeedsNoToken() throws Exception {
		// The slice has no actuator, so getting past security ends in a 404.
		mockMvc.perform(get("/actuator/prometheus").with(remoteAddr("172.18.0.1"))).andExpect(status().isNotFound());
	}

	/** Everything from outside arrives through the container's Caddy, which connects over loopback. */
	@Test
	void securityFilterChain_whenPrometheusAskedThroughCaddy_thenReturnsUnauthorized() throws Exception {
		mockMvc.perform(get("/actuator/prometheus").with(remoteAddr("127.0.0.1"))).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/actuator/prometheus").with(remoteAddr("::1"))).andExpect(status().isUnauthorized());
	}

	@Test
	void securityFilterChain_whenOtherEndpointAskedDirectly_thenReturnsUnauthorized() throws Exception {
		mockMvc.perform(get("/workouts").with(remoteAddr("172.18.0.1"))).andExpect(status().isUnauthorized());
	}

	private static RequestPostProcessor remoteAddr(final String address) {
		return request -> {
			request.setRemoteAddr(address);
			return request;
		};
	}

	/**
	 * The important one: enabling the query parameter on the resolver Spring Security applies to
	 * every request would let credentials travel in the URL across the whole API.
	 */
	@Test
	void securityFilterChain_whenTokenInQueryParameterOnNonTileEndpoint_thenReturnsUnauthorized() throws Exception {
		mockMvc.perform(get("/workouts").param("access_token", TOKEN)).andExpect(status().isUnauthorized());
	}

	/** What an MCP client follows to find the protected resource metadata, and from it the SSO provider. */
	@Test
	void securityFilterChain_whenMcpAskedWithoutToken_thenPointsAtProtectedResourceMetadata() throws Exception {
		mockMvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).content("{}"))
						.andExpect(status().isUnauthorized())
						.andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer resource_metadata=\"" + METADATA + "\""));
	}

	@Test
	void securityFilterChain_whenTokenIsInvalid_thenStillPointsAtProtectedResourceMetadata() throws Exception {
		mockMvc.perform(post("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer not.a.token"))
						.andExpect(status().isUnauthorized())
						.andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("error=\"invalid_token\"")))
						.andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("resource_metadata=\"" + METADATA + "\"")));
	}

	/**
	 * Served without a token, under the path the backend sees through the container's Caddy and
	 * the one RFC 9728 gives for the public MCP endpoint, which Caddy passes on as it is.
	 */
	@ParameterizedTest
	@ValueSource(strings = {"/.well-known/oauth-protected-resource/mcp", "/.well-known/oauth-protected-resource/api/mcp"})
	void protectedResourceMetadata_namesTheMcpEndpointAndTheSsoProvider(final String path) throws Exception {
		mockMvc.perform(get(path))
						.andExpect(status().isOk())
						.andExpect(jsonPath("$.resource").value("https://basecamp.example.com/api/mcp"))
						.andExpect(jsonPath("$.authorization_servers").value(contains(ISSUER)))
						.andExpect(jsonPath("$.scopes_supported").value(contains("openid", "profile", "email", "offline_access")))
						.andExpect(jsonPath("$.bearer_methods_supported").value(contains("header")))
						.andExpect(jsonPath("$.tls_client_certificate_bound_access_tokens").value(false));
	}
}
