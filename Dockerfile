FROM maven:3-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
# A layer of its own, so changing the code does not download the libraries again.
RUN mvn -B -ntp dependency:go-offline
COPY src src
# Tests need Docker (Testcontainers), so they run in CI rather than inside this build.
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-alpine
COPY --from=build /build/target/booking-api-*.jar /app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app.jar"]
