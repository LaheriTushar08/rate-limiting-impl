FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app
COPY SlidingWindowCounterLimiter.java Server.java ./
RUN javac *.java

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /app/*.class ./
EXPOSE 8000
CMD ["java", "Server"]
