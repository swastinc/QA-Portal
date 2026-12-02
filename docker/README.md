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
For a separate local frontend, also set `CORS_ALLOWED_ORIGINS` to its exact origin
(for example `http://localhost:5173`). Localhost is not allowed by default.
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


AI limits and deployment: set `spring.ai.openai.chat.microsoft-deployment-name`
(to `gpt-6-luna`), `spring.ai.openai.base-url` (to the Azure resource root,
`https://qaportallatest-res.cognitiveservices.azure.com`), and the matching API key
through your existing environment/property mappings. The shared adapter calls
`/openai/responses?api-version=2025-04-01-preview`; embedding configuration remains
separate. No environment or properties files are changed by this implementation.

Chat and orchestration share 10 model calls per authenticated user per India
calendar day. Each tool follow-up, orchestration batch, and attempted provider call
counts; failed calls are not refunded. A user action can consume multiple calls.
Usage persists in the `AiDailyUsage` Cosmos container (partition key `/id`, TTL
172800 seconds), created on first use. The application needs container creation
permission, or provision this container with those settings before deployment.
Storage failures block model calls rather than bypassing the quota.

Azure DevOps webhook startup requires `QAPORTAL_WEBHOOK_SECRET` and
`QAPORTAL_WEBHOOK_ALLOWED_CIDRS` (comma-separated CIDR ranges). Configure the
secret and source ranges before starting the application; a missing or blank
value stops startup. `/actuator/health` includes a
`webhookConfiguration` check when startup succeeds. Configure the
CIDRs for the actual immediate peer seen by the Java server and enforce the
AzureDevOps service tag or Microsoft's published service-hook ranges at the
public ingress. Do not trust client-supplied forwarded IP headers. The hook
accepts the shared credential in `X-QAPortal-Webhook-Secret`; the old `secret`
query parameter remains supported for existing subscriptions. Set
`AZURE_DEVOPS_WEBHOOK_URL` to the hook URL without a secret in the URL when using
the header. The hook rejects duplicate event IDs and events older than 24 hours.
The replay cache is per process; keep a single instance until a shared replay
store is added. Azure DevOps service hooks do not generate HMAC request signatures,
so native direct deliveries use the shared credential over HTTPS. A signed-body
requirement needs an intermediate signing gateway and a separate integration.

Webhook JSON is limited to 256 KiB by default; override
`qaportal.webhook.max-payload-bytes` to change the byte limit. The limit also
applies when Content-Length is missing or incorrect. Invalid event structures,
types, duplicate JSON keys, trailing JSON, and unsafe control characters return
400; oversized bodies return 413. Parsing limits nesting to 64 levels and strings
to 64 KiB characters. Only validated work-item events reach SSE subscribers.
Typed envelopes follow the [Azure DevOps event formats](https://learn.microsoft.com/en-us/azure/devops/service-hooks/events?view=azure-devops),
including optional project names, dynamic work-item fields, and rich text.
Rich text remains JSON data; consumers must escape it if rendering it as HTML.

Each call has a conservative 3,000-token input budget: o200k tokenization of the
serialized messages and tool schemas plus 256 tokens reserved for framing.
Oversized context is rejected before spending quota. Output is capped at 500 tokens;
incomplete structured results are rejected. Chat text is capped at 3,000 characters.
SharePoint embedding indexing is separate from this generative-model call quota.
