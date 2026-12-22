# Stage 1: Build native ARM64 Rust release binary
FROM rust:1-slim AS builder

WORKDIR /app
COPY Cargo.toml ./
RUN mkdir -p src && echo "fn main() {}" > src/main.rs && cargo build --release && rm -rf src

COPY src ./src
COPY static ./static
RUN touch src/main.rs && cargo test --release && cargo build --release

# Stage 2: Minimal hardened runtime
FROM debian:trixie-slim

RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY --from=builder /app/target/release/omok-web /app/omok-web

RUN useradd -r -u 1000 -m -s /usr/sbin/nologin appuser && \
    mkdir -p /app/data && \
    chown -R appuser:appuser /app/data

USER appuser
EXPOSE 8087

ENV PORT=8087
ENV DATABASE_PATH=/app/data/omok.db
ENV SSO_AUTHORIZE_URL=https://auth.yhlee.cloud/sso/authorize
ENV SSO_EXCHANGE_URL=http://auth-sso:8088/internal/sso/exchange
ENV SSO_REDIRECT_URI=https://omok.yhlee.cloud/api/auth/sso/callback
ENV SSO_CLIENT_ID=omok

CMD ["/app/omok-web"]
