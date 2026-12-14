FROM eclipse-temurin:21-jre

COPY target/quarkus-app/ /deployments/
USER 1001

EXPOSE 8079
CMD ["java", "-jar", "/deployments/quarkus-run.jar"]
