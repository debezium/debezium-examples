package io.debezium.examples.kstreams.transactionaggregation;

import com.fasterxml.jackson.databind.JsonNode;
import io.debezium.serde.DebeziumSerdes;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.Topology;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Predicate;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.kstream.Repartitioned;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.StoreBuilder;
import org.apache.kafka.streams.state.Stores;
import org.apache.kafka.streams.state.WindowStore;

import java.time.Duration;
import java.util.Collections;
import java.util.regex.Pattern;

public class TransactionAggregatorTopology {
    private static final String REPARTITION_TOPIC_NAME = "transactions-by-id";
    static final String OPEN_TRANSACTIONS_STORE_NAME = "open-transactions";
    static final String TIMEOUT_CLOCK_STORE_NAME = "timeout-clock";
    static final String EMITTED_TRANSACTIONS_STORE_NAME = "emitted-transactions";

    private final Pattern inputPattern;
    private final String outputTopic;
    private final Duration timeout;
    private final Duration markerRetention;
    private final Duration punctuationInterval;

    public TransactionAggregatorTopology(Pattern inputPattern,
                                         String outputTopic,
                                         Duration timeout,
                                         Duration markerRetention,
                                         Duration punctuationInterval) {
        if (markerRetention.compareTo(timeout) <= 0) {
            throw new IllegalArgumentException("Marker retention "
                    + markerRetention
                    + " must be greater than the timeout "
                    + timeout);
        }

        this.inputPattern = inputPattern;
        this.outputTopic = outputTopic;
        this.timeout = timeout;
        this.markerRetention = markerRetention;
        this.punctuationInterval = punctuationInterval;
    }

    public Topology build() {
        StreamsBuilder builder = new StreamsBuilder();

        Serde<byte[]> inputKeySerde = Serdes.ByteArray();

        Serde<JsonNode> inputValueSerde = DebeziumSerdes.payloadJson(JsonNode.class);
        inputValueSerde.configure(Collections.emptyMap(), false);

        Serde<String> txIdSerde = Serdes.String();

        Serde<OpenTransaction> openTransactionSerde = DebeziumSerdes.payloadJson(OpenTransaction.class);
        openTransactionSerde.configure(Collections.emptyMap(), false);

        Serde<AggregatedTransactionStatus> aggregatedTransactionStatusSerde = DebeziumSerdes.payloadJson(
                AggregatedTransactionStatus.class);
        aggregatedTransactionStatusSerde.configure(Collections.emptyMap(), false);

        Serde<AggregatedTransaction> outputValueSerde = DebeziumSerdes.payloadJson(AggregatedTransaction.class);
        outputValueSerde.configure(Collections.emptyMap(), false);

        // Stores open transactions by txID until they are emitted.
        StoreBuilder<KeyValueStore<String, OpenTransaction>> openTransactionsStoreBuilder =
                Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(OPEN_TRANSACTIONS_STORE_NAME),
                        txIdSerde,
                        openTransactionSerde);

        builder.addStateStore(openTransactionsStoreBuilder);

        // Stores the status of each emitted transaction by txID, at its commit time, so that events
        // arriving after the emission (for example, replayed by the connector) are dropped. A marker
        // expires once the store has seen a commit more than the marker retention newer than its own;
        // the 1 ms window only holds that instant.
        StoreBuilder<WindowStore<String, AggregatedTransactionStatus>> emittedTransactionsStoreBuilder =
                Stores.windowStoreBuilder(
                        Stores.persistentWindowStore(
                                EMITTED_TRANSACTIONS_STORE_NAME,
                                markerRetention,
                                Duration.ofMillis(1),
                                false),
                        txIdSerde,
                        aggregatedTransactionStatusSerde);

        builder.addStateStore(emittedTransactionsStoreBuilder);

        // Stores accumulated processing time per task. How long each transaction has been open is
        // calculated from this clock and each transaction's firstSeen.
        StoreBuilder<KeyValueStore<String, Long>> timeoutClockStoreBuilder =
                Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(TIMEOUT_CLOCK_STORE_NAME),
                        Serdes.String(),
                        Serdes.Long());

        builder.addStateStore(timeoutClockStoreBuilder);

        Predicate<byte[], JsonNode> isPartOfTransaction = (key, value) ->
                value.hasNonNull("status") || value.hasNonNull("transaction");

        builder.stream(inputPattern, Consumed.with(inputKeySerde, inputValueSerde))
                // Discard tombstone records emitted by the connector after a DELETE operation.
                .filter((key, value) -> value != null)
                // Discard snapshot events without a transaction block;
                // keep BEGIN and END events, which contain a status.
                .filter(isPartOfTransaction)
                // Use the transaction ID as the key, extracted from the PostgreSQL id (txId:LSN).
                // The LSN changes for each message within the same transaction.
                .selectKey((key, value) -> extractTxId(value))
                // process() does not trigger repartitioning automatically.
                // Repartition by txID to ensure all messages from the same transaction are processed by
                // the same task.
                .repartition(Repartitioned.with(txIdSerde, inputValueSerde).withName(REPARTITION_TOPIC_NAME))
                // Aggregates each transaction's messages in the store and emits the transaction when it closes.
                .process(() -> new TransactionAggregator(timeout, punctuationInterval),
                        OPEN_TRANSACTIONS_STORE_NAME,
                        EMITTED_TRANSACTIONS_STORE_NAME,
                        TIMEOUT_CLOCK_STORE_NAME)
                // Writes each aggregated transaction to the output topic.
                .to(outputTopic, Produced.with(txIdSerde, outputValueSerde));

        return builder.build();
    }

    private static String extractTxId(JsonNode value) {
        String txIdLsn = value.hasNonNull("status")
                ? value.get("id").asText()
                : value.get("transaction").get("id").asText();

        return txIdLsn.substring(0, txIdLsn.indexOf(":"));
    }
}
