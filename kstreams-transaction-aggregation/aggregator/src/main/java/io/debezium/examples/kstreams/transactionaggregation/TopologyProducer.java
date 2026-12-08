package io.debezium.examples.kstreams.transactionaggregation;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import org.apache.kafka.streams.Topology;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.regex.Pattern;

@ApplicationScoped
public class TopologyProducer {

    @ConfigProperty(name = "transactions.input-pattern")
    String inputPattern;

    @ConfigProperty(name = "transactions.output-topic")
    String outputTopic;

    @Produces
    public Topology buildTopology() {
        return new TransactionAggregatorTopology(Pattern.compile(inputPattern), outputTopic).build();
    }
}
