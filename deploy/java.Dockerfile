FROM maven:3.9.12-eclipse-temurin-25 AS build
WORKDIR /src
COPY --from=java-source pom.xml .
COPY --from=java-source src/ src/
RUN --mount=type=cache,target=/root/.m2 mvn -B -DskipTests package

FROM eclipse-temurin:25.0.2_10-jre-alpine
WORKDIR /app
RUN addgroup -S libseat && adduser -S -G libseat libseat
COPY --from=build /src/target/backend-0.0.1-SNAPSHOT.jar app.jar
USER libseat
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
