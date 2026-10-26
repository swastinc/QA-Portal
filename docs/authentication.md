# Backend authentication

The portal uses the Spring backend as a confidential OAuth client (BFF). React
does not acquire, cache, refresh, or transmit OAuth access, ID, or refresh tokens.

## Required Entra and deployment configuration

1. In the existing Entra app registration, add a **Web** redirect URI:
   - Local development: `http://localhost:5173/login/oauth2/code/entra`
   - Production: `https://YOUR-PORTAL-HOST/login/oauth2/code/entra`
   This is a Web authorization code callback, not a SPA callback.
2. Configure the backend's `azuread.client-id`, `azuread.tenant-id`, and
   `azuread.client-secret`. The container profile reads `AZUREAD_CLIENT_ID`,
   `AZUREAD_TENANT_ID`, and `AZUREAD_CLIENT_SECRET` from the environment. Supply
   the production secret through the deployment secret store, never a Vite variable.
3. Set `APP_PUBLIC_BASE_URL` to the browser-visible portal origin, without a
   trailing slash. Its local default is `http://localhost:5173`.
4. The initial server token uses
   `api://CLIENT-ID/access_as_user`; override `AZUREAD_BACKEND_SCOPE` if the
   existing API uses another delegated scope. Preserve the app's delegated Azure
   DevOps and Graph permissions and tenant consent. The backend exchanges the
   server-held API token for downstream tokens through the existing OBO service.
5. Serve the UI and APIs at one public origin. Restart Vite after pulling this
   change: its `/api`, `/oauth2`, and `/login/oauth2` proxies target
   `http://localhost:8080`, configurable with `BACKEND_PROXY_TARGET`.
   `VITE_API_BASE_URL` and the former MSAL frontend settings are no longer used.
6. Use HTTPS in production. The session cookie is Secure by default; the local
   `dev` profile disables Secure for HTTP localhost. Never use the dev profile
   for production. The container staging profile defaults to Secure.

## Local routing and sign-in failures

Open `http://localhost:5173` during development and keep both Vite and the backend
running. The backend's success and failure handlers use `APP_PUBLIC_BASE_URL`,
so a proxy's internal host (`localhost:8080`) cannot become the browser redirect.
An IDE backend without a packaged `static/index.html` also redirects its known UI
routes to that public origin. Packaged deployments continue to serve their bundled
UI. Missing static resources return 404 instead of a generic 500.

If login returns `reason=sign_in_failed`, check the backend warning beginning
`BFF sign-in failed: error=..., entraCode=...`. It contains only sanitized error
identifiers, never the provider response, tokens, codes, claims or credentials.
The missing `index.html` error on the old failure page was a separate routing
problem; it does not identify the OAuth failure. Share the sanitized warning to
diagnose that failure. After restarting the backend, start a fresh sign-in from
the portal rather than reloading a previous OAuth callback, since login state is
single-use and held in backend memory.

## Request flow

1. React reads `GET /api/auth/session`. It returns only authenticated status and
   the user's subject, name, and username. An unauthenticated request gets 401.
2. Sign in navigates to `/api/auth/login`, then Entra. Spring generates state,
   nonce and PKCE. The authorization request and verifier stay on the server.
3. Entra returns an authorization code to the backend callback. Spring validates
   the response and ID token and redeems the code using its client credential.
4. The authenticated server session uses `QA_SESSION`: an opaque session ID in a
   host-only, HttpOnly, SameSite=Strict cookie, Secure on HTTPS deployments, with
   a 30 minute idle timeout. OAuth tokens and the refresh token stay in the server
   session. Spring changes the session ID when authenticating an existing session.
5. A brief same-origin callback document navigates to `/home`. It allows the
   Strict session cookie to be used after returning from the cross-site sign-in.
6. Each API call authenticates the server session. A server-side authorized client
   manager refreshes the API token when necessary. A private request adapter
   supplies that token to the existing OBO service methods; browser-supplied
   authorization and Graph token headers cannot replace it.

`QA_LOGIN_*` is a separate five minute, HttpOnly, SameSite=Lax correlation cookie
scoped to the callback path. Strict cookies are not sent on the cross-site OAuth
callback. This one-time cookie binds the callback to the initiating browser; it
cannot authenticate APIs and contains neither OAuth tokens nor the PKCE verifier.
Parallel login transactions have separate cookies. Expired and replayed login
transactions are rejected.

## Writes, logout, and tabs

All browser API writes require Spring's session-bound CSRF request token. React
gets it from `/api/auth/csrf` and holds it in memory. It is not an authentication
credential and does not replace the HttpOnly session cookie. Fetch and Axios add
the CSRF header; only an explicit CSRF rejection can trigger a single retry.

`POST /api/auth/logout` requires CSRF, invalidates the server session, removes its
OAuth clients and tokens, and clears `QA_SESSION`. It signs out the portal session;
it does not sign the user out of other Microsoft applications. New tabs automatically
use the same cookie. Existing tabs recheck the session and account when focused.
Signing out or switching accounts affects all tabs in that browser profile.

The old code/token upload, token export, debug-token, and session-ID debug endpoints
are removed. On migration the browser deletes the former MSAL storage entries.
The only non-session browser API is the Azure DevOps service-hook POST, which
requires the separately configured `QAPORTAL_WEBHOOK_SECRET`.

Sessions and pending OAuth transactions currently reside in application memory.
Use a single backend instance or sticky routing. Before scaling across instances,
move both session state and OAuth transaction state to a shared protected store.
Restarting a single instance signs its sessions out.

## Verification

Run `mvn '-Dtest=BffSecurityTests,LoginAuthorizationRequestRepositoryTests' test`
and `pnpm build`. After updating the Entra Web redirect URI, restart backend and
Vite, sign in, and open `/home` in a new tab. Browser API requests should use
`QA_SESSION` and a CSRF header for writes, without Authorization or Graph token
headers. JavaScript cannot read `QA_SESSION`; browser developer tools can still
show cookies to the browser's owner.

References: [Spring OAuth2 Login](https://docs.spring.io/spring-security/reference/servlet/oauth2/login/core.html),
[Spring CSRF](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html),
[Microsoft authorization code flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-auth-code-flow).
