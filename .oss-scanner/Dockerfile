FROM eclipse-temurin:25-jdk-noble@sha256:e1a6ad3d4280bd8c0e501c240b51c85534caf2322a2ae9156fc64ed263f3892f

ENV DISABLE_REMOTE_BUILD_CACHE=1

COPY . /src
WORKDIR /src

RUN ./gradlew --no-daemon --max-workers=2 \
    -Porg.gradle.java.installations.auto-download=false build

ADD https://raw.githubusercontent.com/open-telemetry/.github/main/SECURITY.md /src/.oss-scanner/security-policy.md
