FROM eclipse-temurin:21.0.13_9-jdk-noble@sha256:bc12ebd88ffa6dda0092940e179365b05aef8d813b867f9df5a1f168c9a44feb AS build

WORKDIR /workspace

COPY gradle.properties settings.gradle.kts ./
COPY build.gradle.kts build.gradle.kts
COPY gradlew gradlew
COPY gradle gradle
COPY portfolio-domain portfolio-domain
COPY contracts contracts
COPY src src

RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon installDist

FROM eclipse-temurin:21.0.13_9-jre-noble@sha256:b4f9d2a0bc273417cf5219b7b832bbf0493ed500b7b57d5001d9f83374659060

WORKDIR /app

ARG PORTFOLIO_UID=10001
ARG PORTFOLIO_GID=10001

RUN /usr/bin/curl --version \
    && groupadd --gid "${PORTFOLIO_GID}" portfolio \
    && useradd --uid "${PORTFOLIO_UID}" --gid portfolio --home-dir /app --no-create-home --shell /usr/sbin/nologin portfolio \
    && mkdir -p /srv/portfolio/data /srv/portfolio/backups \
    && chown -R portfolio:portfolio /app /srv/portfolio

COPY --from=build --chown=${PORTFOLIO_UID}:${PORTFOLIO_GID} /workspace/build/install/portfolio-api/ /app/
COPY --chmod=0755 docker/healthcheck.sh /app/bin/healthcheck

USER ${PORTFOLIO_UID}:${PORTFOLIO_GID}

EXPOSE 18082

# The image guarantees curl availability at build time; probes do not start a JVM.
HEALTHCHECK --interval=10s --timeout=3s --start-period=10s --retries=12 \
    CMD ["/app/bin/healthcheck"]

ENTRYPOINT ["/app/bin/portfolio-api"]
