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
COPY --from=builder /app/target/release/auth-sso /app/auth-sso

# GID 97 matches dovecot auth group for read-only access to /var/mail/dovecot-users
RUN groupadd -g 97 dovecotauth && \
    useradd -r -u 1000 -G 97 -m -s /usr/sbin/nologin appuser && \
    mkdir -p /app/data && \
    chown -R appuser:appuser /app/data

USER appuser
EXPOSE 8088

ENV PORT=8088
ENV DATABASE_PATH=/app/data/auth.db
ENV DOVECOT_USERS_PATH=/var/mail/dovecot-users
ENV MAIL_DOMAIN=yhlee.cloud
ENV ADMIN_USERS=yhlee,root

CMD ["/app/auth-sso"]
