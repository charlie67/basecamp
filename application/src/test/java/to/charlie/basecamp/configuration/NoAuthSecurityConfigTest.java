package to.charlie.basecamp.configuration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import to.charlie.basecamp.domain.model.ProviderEnum;
import to.charlie.basecamp.domain.service.MapTileService;
import to.charlie.basecamp.domain.service.TopoTileService;
import to.charlie.basecamp.infrastructure.rest.controllers.MapTileController;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With sign-in turned off the server starts without an issuer set, and needs no token. */
@WebMvcTest(controllers = MapTileController.class)
@Import({SecurityConfig.class, McpProperties.class})
@TestPropertySource(properties = "authentik.enabled=false")
class NoAuthSecurityConfigTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private MapTileService mapTileService;

	@MockitoBean
	private TopoTileService topoTileService;

	@Test
	void noAuthSecurityFilterChain_whenRequestHasNoToken_thenServesIt() throws Exception {
		when(mapTileService.getMapTile(any(ProviderEnum.class), anyString(), anyInt(), anyInt(), anyInt()))
						.thenReturn(ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(new byte[]{1, 2, 3}));

		mockMvc.perform(get("/tiles/MAP_BOX/satellite-v9/7/62/40.png")).andExpect(status().isOk());
	}
}
