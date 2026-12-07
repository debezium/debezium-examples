ARG DEBEZIUM_VERSION
FROM quay.io/debezium/connect:${DEBEZIUM_VERSION}
ENV KAFKA_CONNECT_JSON_SMT_DIR=$KAFKA_CONNECT_PLUGINS_DIR/kafka-connect-json-smt
ARG KAFKA_ELASTICSEARCH_VERSION=15.0.1

RUN mkdir $KAFKA_CONNECT_JSON_SMT_DIR
COPY target/json-smt-1.0.0.Final.jar $KAFKA_CONNECT_JSON_SMT_DIR

# Deploy Confluent Elasticsearch sink connector
RUN curl -sSL -o $KAFKA_CONNECT_PLUGINS_DIR/es-connector.zip "https://api.hub.confluent.io/api/plugins/confluentinc/kafka-connect-elasticsearch/versions/${KAFKA_ELASTICSEARCH_VERSION}/archive" && \
    unzip -d $KAFKA_CONNECT_PLUGINS_DIR $KAFKA_CONNECT_PLUGINS_DIR/es-connector.zip && \
    rm -f $KAFKA_CONNECT_PLUGINS_DIR/es-connector.zip

USER kafka
