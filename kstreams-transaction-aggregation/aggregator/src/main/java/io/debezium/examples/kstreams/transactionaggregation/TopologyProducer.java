package io.debezium.examples.kstreams.transactionaggregation;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import org.apache.kafka.streams.Topology;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Duration;
import java.util.regex.Pattern;

@ApplicationScoped
public class TopologyProducer {

    @ConfigProperty(name = "transactions.input-pattern")
    String inputPattern;

    @ConfigProperty(name = "transactions.output-topic")
    String outputTopic;

    @ConfigProperty(name = "transactions.timeout")
    Duration timeout;

    @ConfigProperty(name = "transactions.marker-retention")
    Duration markerRetention;

    @ConfigProperty(name = "transactions.punctuation-interval")
    Duration punctuationInterval;

    @Produces
    public Topology buildTopology() {
        return new TransactionAggregatorTopology(
                Pattern.compile(inputPattern),
                outputTopic, timeout,
                markerRetention,
                punctuationInterval).build();
    }
}
