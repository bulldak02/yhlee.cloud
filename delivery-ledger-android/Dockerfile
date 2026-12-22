FROM gradle:8.9-jdk17 AS builder

ENV ANDROID_SDK_ROOT=/opt/android-sdk
ENV PATH=$PATH:$ANDROID_SDK_ROOT/cmdline-tools/latest/bin:$ANDROID_SDK_ROOT/platform-tools

RUN apt-get update && apt-get install -y --no-install-recommends unzip wget && rm -rf /var/lib/apt/lists/* \
    && mkdir -p $ANDROID_SDK_ROOT/cmdline-tools \
    && wget -q https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip -O /tmp/cmdline-tools.zip \
    && unzip -q /tmp/cmdline-tools.zip -d $ANDROID_SDK_ROOT/cmdline-tools \
    && mv $ANDROID_SDK_ROOT/cmdline-tools/cmdline-tools $ANDROID_SDK_ROOT/cmdline-tools/latest \
    && rm /tmp/cmdline-tools.zip \
    && yes | sdkmanager --licenses > /dev/null \
    && sdkmanager "platform-tools" "platforms;android-34" "build-tools;34.0.0"

WORKDIR /project
COPY . .
RUN --mount=type=secret,id=keystore_pass,target=/run/secrets/keystore_pass \
    KEYSTORE_PASS="$(tr -d '\r\n' < /run/secrets/keystore_pass)" && \
    test -n "$KEYSTORE_PASS" && \
    if [ ! -f release.keystore ]; then \
      keytool -genkeypair -v -keystore release.keystore -alias ledger \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$KEYSTORE_PASS" -keypass "$KEYSTORE_PASS" \
        -dname "CN=DeliveryLedgerLocal, OU=Personal, O=yhlee, L=Seoul, ST=Seoul, C=KR"; \
    fi && \
    KEYSTORE_PASS="$KEYSTORE_PASS" gradle assembleRelease --no-daemon

FROM scratch AS export
COPY --from=builder /project/app/build/outputs/apk/release/app-release.apk /delivery-ledger-local.apk
COPY --from=builder /project/release.keystore /release.keystore
