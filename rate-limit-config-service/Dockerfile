# Build context is the repository root:  docker build -f rate-limit-config-service/Dockerfile .
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
RUN mvn -q -pl rate-limit-config-service -am -DskipTests package

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* && useradd -r -u 1001 app
USER app
WORKDIR /app
COPY --from=build /src/rate-limit-config-service/target/rate-limit-config-service-*-SNAPSHOT.jar app.jar
EXPOSE 8082
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75","-jar","app.jar"]
