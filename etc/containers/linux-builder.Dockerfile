FROM ubuntu:24.04

ENV DEBIAN_FRONTEND=noninteractive

RUN apt-get update && apt-get install -y \
    ca-certificates \
    openjdk-25-jdk \
    maven \
    git \
    cmake \
    ninja-build \
    clang-19 \
    lld-19 \
    python3 \
    ruby \
    perl \
    bison \
    flex \
    gperf \
    libicu-dev \
    pkg-config \
    curl \
    && update-alternatives --install /usr/bin/cc cc /usr/bin/clang-19 100 \
    && update-alternatives --install /usr/bin/c++ c++ /usr/bin/clang++-19 100 \
    && update-alternatives --install /usr/bin/clang clang /usr/bin/clang-19 100 \
    && update-alternatives --install /usr/bin/clang++ clang++ /usr/bin/clang++-19 100 \
    && update-alternatives --install /usr/bin/ld.lld ld.lld /usr/bin/ld.lld-19 100 \
    && rm -rf /var/lib/apt/lists/*

# Build static PIC ICU into /opt/icu-static (no runtime libicu*.so dependency)
RUN curl -fsSL "https://github.com/unicode-org/icu/releases/download/release-79.1/icu4c-79.1-sources.tgz" -o /tmp/icu.tgz \
    && tar -xzf /tmp/icu.tgz -C /tmp \
    && cd /tmp/icu/source \
    && CFLAGS="-fPIC -O3" CXXFLAGS="-fPIC -O3" ./runConfigureICU Linux \
        --prefix=/opt/icu-static \
        --enable-static \
        --disable-shared \
        --disable-samples \
        --disable-tests \
        --disable-extras \
        --disable-icuio \
        --with-data-packaging=static \
    && make -j"$(nproc)" \
    && make install \
    && rm -rf /tmp/icu /tmp/icu.tgz

ENV ICU_STATIC_DIR=/opt/icu-static

WORKDIR /workspace
