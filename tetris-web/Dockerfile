# Stage 1: Build native ARM64 release binary (Debian Trixie / GLIBC 2.41)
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
COPY --from=builder /app/target/release/tetris-web /app/tetris-web

RUN useradd -r -u 1000 -m -s /usr/sbin/nologin appuser && \
    mkdir -p /app/data && chown -R appuser:appuser /app

USER appuser
EXPOSE 8085

ENV PORT=8085
ENV DATABASE_PATH=/app/data/tetris.db

CMD ["/app/tetris-web"]
