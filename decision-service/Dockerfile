# Build from the project root: the model ships inside the image, so code and model roll out together.
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY decision-service/pom.xml .
RUN mvn -q -B dependency:go-offline
COPY decision-service/src ./src
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:17-jre
RUN useradd --system --uid 10001 app
WORKDIR /app
COPY --from=build /src/target/decision-service-1.0.0.jar app.jar
COPY model /model
USER 10001
ENV MODEL_DIR=/model
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:+ExitOnOutOfMemoryError", "-jar", "app.jar"]
