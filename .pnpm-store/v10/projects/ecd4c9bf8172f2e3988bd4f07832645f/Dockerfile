# ---------- build stage ----------
FROM node:22-alpine AS build
WORKDIR /app

RUN corepack enable && corepack prepare pnpm@10.33.0 --activate

# A frozen lockfile prevents deployment builds from silently changing dependencies.
COPY package.json pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile

# Copy source
COPY . .

# Only public Vite values may be supplied at build time. Secrets must stay in
# the backend runtime environment and must never use a VITE_ prefix.
ARG VITE_ORGANIZATION=NC-QA
ARG VITE_ADMIN_NAME=Admin
ARG VITE_ADMIN_EMAIL=""
ENV VITE_ORGANIZATION=${VITE_ORGANIZATION} \
    VITE_ADMIN_NAME=${VITE_ADMIN_NAME} \
    VITE_ADMIN_EMAIL=${VITE_ADMIN_EMAIL}

# Build (Vite outputs to /app/dist)
RUN pnpm build

# ---------- runtime stage ----------
FROM node:22-alpine
RUN npm install --global serve@14.2.4 --no-audit --no-fund
COPY --from=build /app/dist /app/dist

EXPOSE 80
CMD ["serve", "--single", "/app/dist", "--listen", "80"]
