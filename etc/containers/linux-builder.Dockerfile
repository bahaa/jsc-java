FROM ubuntu:24.04

ENV DEBIAN_FRONTEND=noninteractive

RUN apt-get update && apt-get install -y \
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

WORKDIR /workspace