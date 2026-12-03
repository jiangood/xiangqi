FROM debian:bookworm-slim AS build

ARG PIKAFISH_REF=Pikafish-2026-09-06
ARG PIKAFISH_ARCH=x86-64-sse41-popcnt

RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates git make g++ \
 && rm -rf /var/lib/apt/lists/*

RUN git clone --depth 1 --branch "${PIKAFISH_REF}" \
      https://github.com/official-pikafish/Pikafish.git /src

WORKDIR /src/src
# `make build` downloads a default network; the runtime supplies its own, so skip it.
RUN touch pikafish.nnue \
 && make -j"$(nproc)" build ARCH="${PIKAFISH_ARCH}" \
 && rm -f pikafish.nnue

FROM python:3.12-slim

RUN apt-get update \
 && apt-get install -y --no-install-recommends libstdc++6 \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10001 --create-home app

WORKDIR /app
COPY server/app.py .
COPY --from=build /src/src/pikafish .
COPY app/src/main/assets/engine/pikafish.nnue .

ENV PIKAFISH_BIN=/app/pikafish \
    PIKAFISH_NNUE=/app/pikafish.nnue \
    PYTHONUNBUFFERED=1

USER app
EXPOSE 8765
ENTRYPOINT ["python3", "/app/app.py", "--host", "0.0.0.0", "--port", "8765"]
