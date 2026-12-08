ARG DEBEZIUM_VERSION
FROM quay.io/debezium/connect:${DEBEZIUM_VERSION}

ARG OJDBC_VERSION=23.5.0.24.07

# Download Oracle thin JDBC driver (pure Java, no native Instant Client required for LogMiner)
RUN curl -sSL -o /kafka/libs/ojdbc11-${OJDBC_VERSION}.jar \
    "https://repo1.maven.org/maven2/com/oracle/database/jdbc/ojdbc11/${OJDBC_VERSION}/ojdbc11-${OJDBC_VERSION}.jar" && \
    cp /kafka/libs/ojdbc11-${OJDBC_VERSION}.jar $KAFKA_CONNECT_PLUGINS_DIR/debezium-connector-oracle/
