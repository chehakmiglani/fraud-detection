# Build from the project root: the model ships inside the image, so code and model roll out together.
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY decision-service/pom.xml .
# Try again if Maven Central drops the connection; -U ignores the remembered failure.
RUN for n in 1 2 3 4; do mvn -q -B -U dependency:go-offline && exit 0; sleep 15; done; exit 1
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
