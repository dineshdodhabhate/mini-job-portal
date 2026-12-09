FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
COPY MiniJobPortal.java .
RUN javac -encoding UTF-8 -d /app MiniJobPortal.java

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/ ./
COPY web/ web/
ENV PORT=8090
EXPOSE 8090
CMD ["java", "MiniJobPortal"]
