# syntax=docker/dockerfile:1

FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /src
COPY pom.xml .
# Dependencies live in this layer (not a cache mount) so the CI layer cache keeps them until pom.xml changes.
# Cap parallel downloads and retry with backoff to survive transient Maven Central HTTP 429 throttling on CI.
RUN for delay in 5 15 30 0; do \
      if mvn -B -q -Daether.connector.basic.threads=2 dependency:go-offline; then \
        break; \
      fi; \
      if [ "$delay" -eq 0 ]; then exit 1; fi; \
      find /root/.m2/repository -name '*.lastUpdated' -delete 2>/dev/null || true; \
      echo "mvn dependency:go-offline failed; retrying in ${delay}s..." >&2; \
      sleep "$delay"; \
    done
COPY src src
# Tests run in CI (they need Docker for Testcontainers), not inside the image build.
RUN for delay in 5 15 30 0; do \
      if mvn -B -q -Daether.connector.basic.threads=2 package -Dmaven.test.skip=true; then \
        break; \
      fi; \
      if [ "$delay" -eq 0 ]; then exit 1; fi; \
      find /root/.m2/repository -name '*.lastUpdated' -delete 2>/dev/null || true; \
      echo "mvn package failed; retrying in ${delay}s..." >&2; \
      sleep "$delay"; \
    done \
    && mv target/cinema-*.jar app.jar \
    && java -Djarmode=tools -jar app.jar extract --layers --destination extracted

FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS runtime
# Pick up Alpine security fixes released after the base image was built (DEP1: openssl, zlib). A cached layer
# keeps the packages of the build that made it, so rebuild without cache (or rescan with Trivy) to pick up later ones.
RUN apk upgrade --no-cache && addgroup -S app && adduser -S app -G app
USER app
WORKDIR /app
COPY --from=build /src/extracted/dependencies/ ./
COPY --from=build /src/extracted/spring-boot-loader/ ./
COPY --from=build /src/extracted/snapshot-dependencies/ ./
COPY --from=build /src/extracted/application/ ./
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD wget -q -O /dev/null "http://127.0.0.1:${MANAGEMENT_SERVER_PORT:-${SERVER_PORT:-8080}}/actuator/health" || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
