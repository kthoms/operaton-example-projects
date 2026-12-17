# Capitol Bash worker: the external task client for Bash and the photo-check handler on Alpine.
#
# Build context is the example root (nothing is compiled, so there is no ARTIFACTS argument):
#   docker build -f worker-bash/Dockerfile -t capitol-worker-bash .
#
# Runtime environment: ENGINE_REST_URL, ENGINE_USER, ENGINE_PASSWORD, PORTAL_INTERNAL_URL, PORTAL_INTERNAL_TOKEN,
# OLLAMA_BASE_URL (OpenAI-style, ending in /v1), LLM_VISION_MODEL (default qwen2.5vl:3b), OLLAMA_TIMEOUT (seconds,
# default 600), PHOTO_CHECK_MAX_BYTES (photo bytes per request to the model, default 16 MiB). Any ETC_* setting of the client (see its README) can be set, e.g. ETC_LOG_LEVEL; the image
# defaults ETC_RETRY_TIMEOUT (ms between the attempts of a failed task) to 10000.
FROM docker.io/library/alpine:3.22

# bash 5, curl, jq >= 1.7 (the client refuses 1.6), coreutils (base64 -w0) and procps-ng (pgrep, used by the client).
RUN apk add --no-cache bash curl jq coreutils procps-ng

# The client is a single file fetched from its release tag and checked against the checksum of that release.
ARG ETC_URL=https://raw.githubusercontent.com/kthoms/operaton-extensions/clients/bash/v0.1.0/clients/bash/operaton-etc.sh
ARG ETC_SHA256=00cb502e840c7f8772681e7c1c1b67b14acf092e3a5bf34ee49b62b49f4f21bb
RUN mkdir -p /app/handlers \
    && curl -fsSL -o /app/operaton-etc.sh "${ETC_URL}" \
    && echo "${ETC_SHA256}  /app/operaton-etc.sh" | sha256sum -c -

COPY worker-bash/worker.sh /app/worker.sh
COPY worker-bash/handlers/photo-check.sh /app/handlers/photo-check.sh

# OpenShift runs the container as an arbitrary user in group 0: everything is readable and executable for the group,
# the handler writes only below the temporary directory.
RUN chown -R 1001:0 /app && chmod -R g=u /app && chmod 0755 /app/worker.sh /app/handlers/photo-check.sh
ENV ETC_RETRY_TIMEOUT=10000
USER 1001
WORKDIR /app

ENTRYPOINT ["/app/worker.sh"]
