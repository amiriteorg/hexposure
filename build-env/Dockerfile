# Everything that is needed to build Hexposure: Android SDK and NDK, the Hexagon compiler for the
# NPU parts, and Zig for Kengine. Build it with build-env/image.sh.
FROM ubuntu:24.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends \
      ca-certificates curl unzip xz-utils git python3 openjdk-21-jdk-headless \
      cmake ninja-build ccache build-essential clang libomp-dev file libncurses6 libtinfo6 rsync >/dev/null \
 && rm -rf /var/lib/apt/lists/*

ARG HEXAGON_SDK=6.7.0.0
ARG HEXAGON_SHA256=00725fc449916d7b9af2c2a3c6b54d61f3c872d5dbc1d3ca3fd2f839b1d5dc70
RUN mkdir -p /opt/hexagon && cd /opt/hexagon \
 && curl -fsSL --retry 5 -o sdk.tar.xz https://github.com/snapdragon-toolchain/hexagon-sdk/releases/download/v${HEXAGON_SDK}/hexagon-sdk-v${HEXAGON_SDK}-amd64-lnx.tar.xz \
 && echo "${HEXAGON_SHA256}  sdk.tar.xz" | sha256sum -c - \
 && tar xf sdk.tar.xz && rm sdk.tar.xz && ls

ARG ZIG=0.17.1
ARG ZIG_SHA256=3581863e3cbcfd0fce0efc682ce7e9e93da96668a977791d356a26d2a7e9b17a
RUN cd /opt && curl -fsSL --retry 5 -o zig.tar.xz https://ziglang.org/download/${ZIG}/zig-x86_64-linux-${ZIG}.tar.xz \
 && echo "${ZIG_SHA256}  zig.tar.xz" | sha256sum -c - \
 && tar xf zig.tar.xz && rm zig.tar.xz && mv zig-* zig

ENV ANDROID_HOME=/opt/android ANDROID_SDK_ROOT=/opt/android
ENV ANDROID_NDK=/opt/android/ndk/28.2.13676358
ARG CMDLINE=17093898
RUN mkdir -p $ANDROID_HOME/cmdline-tools && cd $ANDROID_HOME/cmdline-tools \
 && curl -fsSL --retry 5 -o t.zip https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE}_latest.zip \
 && unzip -q t.zip && rm t.zip && mv cmdline-tools latest \
 && yes | latest/bin/sdkmanager --licenses >/dev/null \
 && latest/bin/sdkmanager "platform-tools" "platforms;android-37.0" "build-tools;37.0.0" "ndk;28.2.13676358" >/dev/null
ENV PATH=/opt/zig:/opt/android/platform-tools:/opt/android/cmdline-tools/latest/bin:/usr/sbin:/usr/bin:/sbin:/bin
