# Stage 1: Build native ARM64 Rust release binary
FROM rust:1-slim AS builder

WORKDIR /app
COPY Cargo.toml ./
RUN mkdir -p src && echo "fn main() {}" > src/main.rs && cargo build --release && rm -rf src

COPY src ./src
COPY static ./static
RUN touch src/main.rs && cargo test --release && cargo build --release

# Stage 2: Extract self-hosted EmulatorJS v4.2.3 (loader + essential arcade/retro cores only)
FROM debian:trixie-slim AS emu

RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates curl p7zip-full \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /emu
RUN curl -fsSL "https://github.com/EmulatorJS/EmulatorJS/releases/download/v4.2.3/4.2.3.7z" -o ejs.7z \
    && mkdir -p /emu/raw /emu/dist/cores/reports /emu/dist/compression /emu/dist/localization \
    && 7z x ejs.7z -o/emu/raw -y >/dev/null \
    && rm -f ejs.7z \
    && SRC="$(if [ -d /emu/raw/data ]; then echo /emu/raw/data; else echo /emu/raw; fi)" \
    && cp "$SRC/loader.js" "$SRC/emulator.min.js" "$SRC/emulator.min.css" /emu/dist/ \
    && cp -r "$SRC/compression/." /emu/dist/compression/ \
    && (cp "$SRC/localization/ko.json" /emu/dist/localization/ 2>/dev/null || true) \
    && (cp "$SRC/localization/en.json" /emu/dist/localization/ 2>/dev/null || true) \
    && for core in fbneo mame2003_plus snes9x fceumm mgba genesis_plus_gx dosbox_pure; do \
         find "$SRC/cores" -maxdepth 1 -type f -name "${core}*" -exec cp {} /emu/dist/cores/ \; ; \
         (cp "$SRC/cores/reports/${core}.json" /emu/dist/cores/reports/ 2>/dev/null || true); \
       done \
    && if ! ls /emu/dist/cores/dosbox_pure* >/dev/null 2>&1; then \
         curl -fsSL "https://cdn.emulatorjs.org/stable/data/cores/dosbox_pure-thread-wasm.data" -o /emu/dist/cores/dosbox_pure-thread-wasm.data \
         && curl -fsSL "https://cdn.emulatorjs.org/stable/data/cores/reports/dosbox_pure.json" -o /emu/dist/cores/reports/dosbox_pure.json; \
       fi \
    && sed -i 's/if(\["arcade","mame"\].includes(this.getCore(!0)))/if(["arcade","mame","dos"].includes(this.getCore(!0)))/' /emu/dist/emulator.min.js \
    && grep -qF 'if(["arcade","mame","dos"].includes(this.getCore(!0)))' /emu/dist/emulator.min.js \
    && sed -i 's#this\.setupDisksMenu(),this\.gameManager\.getDiskCount()>1||(this\.diskParent\.style\.display="none"),this\.setupSettingsMenu()#this.setupSettingsMenu(),this.setupDisksMenu(),this.gameManager.getDiskCount()>1||(this.diskParent.style.display="none")#' /emu/dist/emulator.min.js \
    && grep -qF 'this.setupSettingsMenu(),this.setupDisksMenu(),this.gameManager.getDiskCount()>1||(this.diskParent.style.display="none")' /emu/dist/emulator.min.js \
    && sed -i 's#menuOptionChanged(t,e){this\.saveSettings(),this\.allSettings\[t\]=e,#menuOptionChanged(t,e){this.saveSettings(),this.allSettings||(this.allSettings={}),this.allSettings[t]=e,#' /emu/dist/emulator.min.js \
    && grep -qF 'menuOptionChanged(t,e){this.saveSettings(),this.allSettings||(this.allSettings={}),this.allSettings[t]=e,' /emu/dist/emulator.min.js \
    && ls -lh /emu/dist /emu/dist/cores /emu/dist/cores/reports \
    && rm -rf /emu/raw

# Stage 3: Minimal hardened runtime
FROM debian:trixie-slim

RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY --from=builder /app/target/release/arcade-web /app/arcade-web
COPY --from=emu /emu/dist /app/emulatorjs

RUN useradd -r -u 1000 -m -s /usr/sbin/nologin appuser && \
    mkdir -p /app/data /app/roms /app/media && \
    chown -R appuser:appuser /app/data && \
    chmod -R a+rX /app/emulatorjs

USER appuser
EXPOSE 8086

ENV PORT=8086
ENV DATABASE_PATH=/app/data/arcade.db
ENV ROMS_DIR=/app/roms
ENV MEDIA_DIR=/app/media
ENV EMULATORJS_DIR=/app/emulatorjs

CMD ["/app/arcade-web"]
