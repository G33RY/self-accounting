# syntax=docker/dockerfile:1
#
# The accounting app image: the Spring Boot jar plus the built frontend, served from APP_STATIC_DIR.
# Built on your machine for the server (amd64) by deploy/build-image.sh (which deploy/ship.sh runs), from the
# repository root. Every dependency, the owner's spring-platform included, comes from Maven Central, so
# the build needs no credentials.
# FRONTEND=build runs `pnpm build` in frontend/ (needs frontend/package.json and pnpm-lock.yaml).
# FRONTEND=none ships a placeholder page instead.
#
# The frontend and backend stages run on the build machine's own platform ($BUILDPLATFORM): their
# output (static files, a jar) is platform-independent, and Gradle under amd64 emulation on an
# arm64 Mac would be many times slower. Only the runtime stage is amd64.

ARG FRONTEND=none

# --- Frontend: real build ---------------------------------------------------------------------
FROM --platform=$BUILDPLATFORM node:26-alpine3.25 AS frontend-build
WORKDIR /src/frontend
# pnpm-workspace.yaml carries pnpm settings the install needs (minimumReleaseAge exclusions).
COPY frontend/package.json frontend/pnpm-lock.yaml frontend/pnpm-workspace.yaml ./
# Node 25+ no longer bundles corepack: install the pnpm version package.json pins (packageManager),
# or the current major if it pins none.
RUN version=$(node -p "((require('./package.json').packageManager || 'pnpm@11').split('@')[1] || '11').split('+')[0]") \
 && npm install --global "pnpm@${version}"
RUN --mount=type=cache,id=accounting-pnpm-store,target=/root/.local/share/pnpm/store \
    pnpm install --frozen-lockfile
COPY frontend/ ./
RUN pnpm build

# --- Frontend: placeholder while there is no frontend ------------------------------------------
FROM --platform=$BUILDPLATFORM alpine:3.25 AS frontend-none
RUN mkdir -p /src/frontend/dist \
 && printf '%s\n' '<!doctype html><html lang="hu"><meta charset="utf-8"><title>Self-accounting</title>' \
      '<p>A webes felület még nincs telepítve; az API működik.</p></html>' > /src/frontend/dist/index.html

FROM frontend-${FRONTEND} AS frontend

# --- Backend ----------------------------------------------------------------------------------
# A named stage, so the JDK is the build machine's architecture: `COPY --from=<image>` would take the
# target platform's (amd64) JDK, which the backend stage cannot run.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-noble AS jdk-21

FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk-noble AS backend
# The Gradle daemon runs on JDK 21 (backend/gradle/gradle-daemon-jvm.properties: detekt 1.23 cannot
# run on 25); the code compiles on the image's JDK 25 toolchain. Gradle's auto-detection finds both
# under /opt/java, so the build never downloads a JDK.
COPY --from=jdk-21 /opt/java/openjdk /opt/java/jdk-21
# Bounded so the build fits a small builder VM (colima's default is 2 GiB): one Gradle JVM with the
# Kotlin compiler inside it instead of a separate Kotlin daemon, one worker, and capped metaspace and
# code cache (the daemon also loads Gradle's own Kotlin compiler for build-logic). The image is never
# built from a locally published library (-PplatformRepository=mavenLocal).
ENV GRADLE_USER_HOME=/gradle-home \
    GRADLE_OPTS="-Xmx64m"
ARG GRADLE_FLAGS="--no-daemon --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process \
 -Porg.gradle.java.installations.auto-download=false"
ARG GRADLE_JVMARGS="-Xmx900m -XX:MaxMetaspaceSize=384m -XX:ReservedCodeCacheSize=96m -XX:+UseSerialGC"
# jOOQ codegen migrates a throwaway Postgres during the build (deploy/with-codegen-db.sh): the major
# version production runs (docker-compose.yml), from the PostgreSQL project's apt repository, without
# the package's default cluster. A cached layer.
RUN apt-get update \
 && apt-get install --yes --no-install-recommends postgresql-common \
 && /usr/share/postgresql-common/pgdg/apt.postgresql.org.sh -y \
 && echo 'create_main_cluster = false' >> /etc/postgresql-common/createcluster.conf \
 && apt-get install --yes --no-install-recommends postgresql-18 \
 && rm -rf /var/lib/apt/lists/*
COPY deploy/with-codegen-db.sh /src/deploy/
COPY deploy/db-init /src/deploy/db-init
WORKDIR /src/backend
# The wrapper first, so the Gradle distribution download is cached separately.
COPY backend/gradlew ./
COPY backend/gradle ./gradle
RUN --mount=type=cache,id=accounting-gradle,target=/gradle-home \
    ./gradlew $GRADLE_FLAGS "-Dorg.gradle.jvmargs=$GRADLE_JVMARGS" --version
COPY backend/ ./
# bootJar does not run the tests; run `./gradlew build` before shipping (ship.sh does not).
RUN --mount=type=cache,id=accounting-gradle,target=/gradle-home \
    --mount=type=tmpfs,target=/codegen-db \
    # Codegen in a Gradle run of its own: jOOQ's classes in the same JVM leave the Kotlin compiler
    # too little metaspace within these bounds.
    CODEGEN_PGDATA=/codegen-db /src/deploy/with-codegen-db.sh sh -c ' \
      ./gradlew $GRADLE_FLAGS "-Dorg.gradle.jvmargs=$GRADLE_JVMARGS" :app:jooqCodegen \
      && ./gradlew $GRADLE_FLAGS "-Dorg.gradle.jvmargs=$GRADLE_JVMARGS" :app:bootJar' \
 && cp app/build/libs/app.jar /app.jar

# --- Runtime (linux/amd64) ---------------------------------------------------------------------
FROM eclipse-temurin:25-jre-noble AS runtime
# curl only for the container healthcheck.
RUN apt-get update \
 && apt-get install --yes --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system --gid 10001 accounting \
 && useradd --system --uid 10001 --gid accounting --home-dir /app --shell /usr/sbin/nologin accounting \
 && mkdir -p /data \
 && chown accounting:accounting /data
WORKDIR /app
COPY --from=backend --chown=root:root /app.jar /app/app.jar
COPY --from=frontend --chown=root:root /src/frontend/dist /app/static
ENV APP_STATIC_DIR=/app/static \
    SERVER_PORT=8080 \
    # Heap is a share of the container memory limit; the rest is metaspace, threads and buffers.
    # SerialGC: one small heap, few cores, lowest footprint.
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"
USER accounting
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
