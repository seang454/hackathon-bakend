# Stage 1: Build bootable JAR
FROM eclipse-temurin:21-jdk-alpine AS builder
WORKDIR /app
COPY gradlew settings.gradle build.gradle ./
COPY gradle ./gradle
# Maven Central sometimes refuses shared build machines (429), so wait and try again.
# Files that did arrive are kept between the tries.
RUN chmod +x gradlew && for pause in 30 60 120 0; do \
      ./gradlew downloadDependencies --no-daemon && exit 0; \
      echo "Download failed, waiting $pause seconds"; sleep $pause; \
    done; exit 1
COPY src ./src
RUN ./gradlew bootJar -x test --no-daemon

# Stage 2: Minimal non-root runtime image
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S appgroup && adduser -S appuser -G appgroup
COPY --from=builder /app/build/libs/*.jar app.jar
ENV SPRING_PROFILES_ACTIVE=prod
USER appuser
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
  CMD wget -qO- http://localhost:8080/actuator/health | grep -q '"status":"UP"' || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
