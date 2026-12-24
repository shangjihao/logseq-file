# NOTE: please keep it in sync with .github pipelines
# NOTE: before running the build-docker GH action for testing,
#       edit build-docker.yml and change the release channel from :latest to :testing

# Builder image
FROM clojure:temurin-21-tools-deps-bookworm-slim AS builder

ARG DEBIAN_FRONTEND=noninteractive

# Install build dependencies
RUN apt-get update && apt-get install -y --no-install-recommends \
    curl \
    ca-certificates \
    apt-transport-https \
    gpg \
    build-essential \
    libcairo2-dev \
    libpango1.0-dev \
    libjpeg-dev \
    libgif-dev \
    librsvg2-dev \
    && rm -rf /var/lib/apt/lists/*

# Install Node.js & pnpm
RUN curl -sL https://deb.nodesource.com/setup_22.x | bash - && \
    apt-get update && apt-get install -y --no-install-recommends nodejs && \
    rm -rf /var/lib/apt/lists/* && \
    corepack enable && corepack prepare pnpm@10.33.0 --activate

WORKDIR /data

# Build Logseq static resources from the current checkout instead of cloning upstream
COPY . .

RUN PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=true pnpm install --frozen-lockfile && \
    pnpm release

# Web App Runner image
FROM nginx:1.24.0-alpine3.17

COPY --from=builder /data/static /usr/share/nginx/html
