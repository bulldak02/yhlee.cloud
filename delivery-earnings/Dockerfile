FROM rust:1-slim AS builder

WORKDIR /app

# Cache dependencies first
COPY Cargo.toml ./
RUN mkdir src && echo "fn main() {}" > src/main.rs
RUN cargo build --release && rm -rf src

# Build actual application
COPY src ./src
COPY static ./static
RUN touch src/main.rs && cargo test --release && cargo build --release

FROM debian:trixie-slim

RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    tzdata \
    poppler-utils \
    tesseract-ocr \
    tesseract-ocr-kor \
    && rm -rf /var/lib/apt/lists/*

ENV TZ=Asia/Seoul

WORKDIR /app
COPY --from=builder /app/target/release/delivery-earnings /usr/local/bin/delivery-earnings

RUN useradd -r -u 1000 -m -s /usr/sbin/nologin appuser && \
    mkdir -p /app/data && \
    chown -R appuser:appuser /app

ENV PORT=8080
ENV DATABASE_PATH=/app/data/earnings.db
VOLUME ["/app/data"]
EXPOSE 8080

USER appuser
CMD ["delivery-earnings"]
