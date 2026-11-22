# syntax=docker/dockerfile:1
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY libs-repo libs-repo
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B dependency:go-offline
COPY src src
RUN --mount=type=cache,target=/root/.m2 ./mvnw -q -B -DskipTests package && \
    mv target/*.jar /app.jar
# El jar se extrae en sus capas (BOOT-INF/layers.idx) para que cada versión nueva solo cambie la capa
# `application` (~2-3 MB): las dependencias (~100 MB) quedan en una capa propia que el registro y el
# servidor reutilizan mientras pom.xml no cambie. Las fechas se fijan para que la misma entrada produzca
# siempre la misma capa (si no, cada compilación tendría otra huella aunque los archivos fueran iguales).
RUN java -Djarmode=tools -jar /app.jar extract --layers --destination /extracted && \
    find /extracted -exec touch -h -d @315532800 {} +

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* && \
    useradd -r -u 10001 app
WORKDIR /app
# De la que menos cambia a la que más: cada COPY es una capa de la imagen.
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER app
ENV PORT=8080 SPRING_PROFILES_ACTIVE=prod JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
