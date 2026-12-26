# BaseCamp

## Running without sign-in

Set `AUTHENTIK_ENABLED=false` on the container to turn sign-in off everywhere: the API accepts
requests without a token, the site opens without signing in, and `/config.js` tells the iOS app not
to ask for it either. `AUTH_ISSUER_URI`, `FRONTEND_AUTH_AUTHORITY` and `FRONTEND_AUTH_CLIENT_ID`
aren't needed then. Anyone who can reach the server can read and change everything on it, so only do
this on a network you trust.

## MCP server

The backend is also an [MCP](https://modelcontextprotocol.io) server, so AI assistants such as
Claude can read the summits and their weather. It listens at `https://<your host>/api/mcp`
(Streamable HTTP, stateless) and has two read-only tools:

| Tool                 | What it gives                                                                                                                                                                                 |
|----------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `list_summits`       | The summits in a bounding box, highest first: id, name, position and height. The same peaks the map's summits layer shows.                                                                    |
| `get_summit_weather` | The hour-by-hour forecast at each summit's own height: temperature, feels-like, wind, humidity, rain, whether it is in the cloud and the cloud base. By `summitIds`, or the highest in the box. |

### Signing in

The MCP server signs users in through the same SSO provider (Authentik) as the site, using the
[MCP authorization flow](https://modelcontextprotocol.io/specification/2025-11-25/basic/authorization):

1. A client that calls `/api/mcp` without a token gets a `401` whose `WWW-Authenticate` header
   points at the protected resource metadata (RFC 9728), at
   `/api/.well-known/oauth-protected-resource/mcp`.
2. That names Authentik's issuer as the authorization server, so the client opens a browser to
   sign in there (authorization code flow with PKCE).
3. The client sends the access token Authentik gives it as a bearer token, which the backend
   checks just as it does the site's.

For this to work:

- **Set `PUBLIC_URL`** on the container to the site's public address followed by `/api`, e.g.
  `https://basecamp.example.com/api`. The backend sits behind Caddy and TLS, so it cannot work
  out its own public address, and the metadata has to name it.
- **Register the MCP client in Authentik.** Authentik has no dynamic client registration, so
  MCP clients use a client ID registered ahead of time. The simplest is the site's own BaseCamp
  OAuth2 provider (a public client): add the MCP client's redirect URI to it, as below. Using
  the same provider means the tokens have the issuer the backend already trusts. If the
  provider does not yet give refresh tokens, add the `offline_access` scope mapping to it so
  the client stays signed in.

#### Claude Code

Add `http://localhost:8765/callback` to the provider's redirect URIs (any free port will do),
then:

```sh
claude mcp add --transport http --client-id <basecamp client id> --callback-port 8765 \
  basecamp https://basecamp.example.com/api/mcp
```

Run `/mcp` in Claude Code and choose to authenticate; it opens Authentik in the browser.

#### Claude (claude.ai and the apps)

Add `https://claude.ai/api/mcp/auth_callback` to the provider's redirect URIs. Then in
Settings → Connectors, add a custom connector with the URL
`https://basecamp.example.com/api/mcp`, and under its advanced settings give the BaseCamp
client ID.

### Configuration

| Property / env var                                              | Default                                | Meaning                                                                                                         |
|-----------------------------------------------------------------|----------------------------------------|-----------------------------------------------------------------------------------------------------------------|
| `mcp.public-url` / `PUBLIC_URL`                                 | empty (taken from the request)         | The backend's public address, the site's followed by `/api`.                                                    |
| `mcp.scopes`                                                    | `openid,profile,email,offline_access`  | The scopes clients are told to ask Authentik for.                                                               |
| `spring.ai.mcp.server.enabled`                                  | `true`                                 | Turns the MCP server off.                                                                                       |
| `spring.security.oauth2.resourceserver.jwt.audiences`           | none                                   | Optionally, the client IDs whose tokens are accepted, across the whole API; none means any from the issuer.     |

With `authentik.enabled=false` (the `local` profile) the MCP server, like the rest of the API,
needs no token, so it can be tried with the MCP Inspector at `http://localhost:8080/mcp`.
