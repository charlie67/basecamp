package to.charlie.basecamp.configuration;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * The MCP server at {@code /mcp}, and what it tells MCP clients about signing in.
 *
 * <p>An MCP client that is refused for want of a token is pointed at this server's protected
 * resource metadata (RFC 9728), which names the SSO provider as the authorization server. The
 * client then signs in there itself, as the site does, and sends the access token it gets.
 */
@Configuration
@ConfigurationProperties(prefix = "mcp")
@Getter
@Setter
public class McpProperties {

	/**
	 * The backend's address as the internet reaches it, without a trailing slash: the site's own
	 * address followed by {@code /api}, for instance {@code https://basecamp.example.com/api}.
	 * The backend sits behind the container's Caddy and the TLS in front of that, so it cannot
	 * tell this from the requests it gets. Left empty, it is taken from each request, which is
	 * right only when the backend is reached directly, as in local development.
	 */
	private String publicUrl = "";

	/** The scopes a client asks the SSO provider for: the site's, so a refresh token comes too. */
	private List<String> scopes = List.of("openid", "profile", "email", "offline_access");

	/** The name MCP clients may show for this server when asking to sign in. */
	private String resourceName = "Basecamp";
}
