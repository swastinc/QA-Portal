Build and run both the React frontend and Spring Boot backend in one container
from the repository root. Docker builds both applications; no local Node or Maven
installation is needed. Spring Boot serves the React files and `/api/*` on port
8080.

PowerShell build example:

```powershell
docker build -t ncassure `
  --build-arg VITE_ORGANIZATION="<azure-devops-organization>" `
  .
```

The image includes `docker/application-staging.properties`, which maps the
backend environment variables and contains no credentials. Supply the backend
settings at runtime, for example using a local environment file:

```powershell
docker run --rm --name ncassure -p 8080:8080 --env-file .env.local ncassure
```

The environment file must include the Azure AI Search key, Azure OpenAI endpoint,
key and deployment names, `AZUREAD_CLIENT_ID`, `AZUREAD_CLIENT_SECRET`,
`AZUREAD_TENANT_ID`, `AZURE_AD_GROUP_ID`, `AZURE_DEVOPS_WEBHOOK_URL`, and
`QAPORTAL_WEBHOOK_SECRET`. Set `APP_PUBLIC_BASE_URL` to the browser-visible origin
(for example `https://ncqaportal.azurewebsites.net`). Cosmos accepts either the existing `AZURE_COSMOS_*`
aliases or `SPRING_CLOUD_AZURE_COSMOS_ENDPOINT`, `SPRING_CLOUD_AZURE_COSMOS_KEY`,
and `SPRING_CLOUD_AZURE_COSMOS_DATABASE` directly.

Set `AZURE_OPENAI_CHAT_DEPLOYMENT` and `AZURE_OPENAI_EMBED_DEPLOYMENT` to the
actual deployment names on the resource identified by `AZURE_OPENAI_ENDPOINT`.
Azure's v1 API expects the deployment name in its `model` field, so a model ID
such as `gpt-5.4` is valid here only if that is also the deployment name. The
API key must belong to that same resource.

To override the bundled defaults, mount your existing staging file read-only:

```powershell
docker run --rm --name ncassure -p 8080:8080 `
  --mount "type=bind,source=$((Get-Location).Path)/src/main/resources/application-staging.properties,target=/app/config/application-staging.properties,readonly" `
  ncassure
```

For HTTP-only local container testing, set `APP_PUBLIC_BASE_URL=http://localhost:8080`
and `SESSION_COOKIE_SECURE=false` explicitly, then open http://localhost:8080. Register
`http://localhost:8080/login/oauth2/code/entra` as a **Web** redirect URI in Entra.
Production must use HTTPS and Secure cookies (the default). Backend configuration can also be supplied using `--env-file`
with Spring-compatible environment variable names. Local `.env` files and
backend dev/local/staging property files are excluded from the image.

For deployment, set `APP_PUBLIC_BASE_URL=https://your-host` and
`CORS_ALLOWED_ORIGINS=https://your-host` at runtime. Register
`https://your-host/login/oauth2/code/entra` as a Web redirect URI. Authentication
configuration and client secrets belong to the backend runtime, not frontend build
arguments. The root image serves UI and APIs at the same origin. A standalone
frontend image requires an ingress that also routes `/api`, `/oauth2`, and
`/login/oauth2` to the backend on that same public origin. See
[the BFF authentication configuration](../docs/authentication.md).

The default backend profile is `staging`; override it with
`-e SPRING_PROFILES_ACTIVE=your-profile` and mount the corresponding configuration
under `/app/config`. On Azure App Service, supply the backend environment
variables as app settings and route container traffic to port 8080 (using
`WEBSITES_PORT=8080` for classic custom containers, or target port 8080 for
sidecar-enabled hosting). Rebuild and redeploy after changing the bundled
configuration. Java serves the frontend and API on port 8080. Direct visits
and refreshes of `/`, `/login`, `/home`, and `/auth/callback` load the React app.
The entrypoint runs Java as the container's main process so Docker shutdown
signals reach it directly.
