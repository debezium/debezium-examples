package io.debezium.examples.kstreams.transactionaggregation;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.processor.PunctuationType;
import org.apache.kafka.streams.processor.api.ContextualProcessor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.WindowStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Aggregates transaction events by transaction ID, storing open transactions until all expected
 * events arrive or the timeout expires. Emits COMPLETE transactions when all events are received
 * and INCOMPLETE transactions after the timeout. Drops messages belonging to already emitted
 * transactions.
 */
class TransactionAggregator extends ContextualProcessor<String, JsonNode, String, AggregatedTransaction> {

    private static final Logger LOG = LoggerFactory.getLogger(TransactionAggregator.class);
    private static final String CLOCK_KEY = "clock-key";
    private final Duration timeout;
    private final Duration punctuationInterval;
    private KeyValueStore<String, OpenTransaction> openTransactions;
    private KeyValueStore<String, Long> timeoutClock;
    private WindowStore<String, AggregatedTransactionStatus> emittedTransactions;

    TransactionAggregator(Duration timeout, Duration punctuationInterval) {
        this.timeout = timeout;
        this.punctuationInterval = punctuationInterval;
    }

    @Override
    public void init(ProcessorContext<String, AggregatedTransaction> context) {
        super.init(context);
        openTransactions = context.getStateStore(TransactionAggregatorTopology.OPEN_TRANSACTIONS_STORE_NAME);
        timeoutClock = context.getStateStore(TransactionAggregatorTopology.TIMEOUT_CLOCK_STORE_NAME);
        emittedTransactions = context.getStateStore(TransactionAggregatorTopology.EMITTED_TRANSACTIONS_STORE_NAME);

        // Each punctuation advances the clock by one interval, not by elapsed wall-clock time;
        // a pause of any duration counts as a single interval. This way open transactions don't age while
        // the aggregator is stopped.
        context.schedule(punctuationInterval, PunctuationType.WALL_CLOCK_TIME, timestamp -> checkTimeout());
    }

    @Override
    public void process(Record<String, JsonNode> record) {
        String txId = record.key();
        JsonNode value = record.value();
        String status = value.path("status").asText();
        long tsMs = extractTsMs(value);

        // BEGIN carries nothing the aggregator needs. Opening a state on it would leave, if no event
        // followed, an empty transaction that the timeout would emit as INCOMPLETE.
        if ("BEGIN".equals(status)) {
            return;
        }

        // Checks whether the transaction was already emitted. The lookup uses the message's commit ts_ms,
        // the instant the marker was written with: every message of a Postgres transaction carries it.
        AggregatedTransactionStatus marker = emittedTransactions.fetch(txId, tsMs);
        if (marker != null) {
            LOG.info("Dropping a message of transaction {}, already emitted as {}", txId, marker);
            return;
        }

        OpenTransaction current = openTransactions.get(txId);

        if (current == null) {
            current = new OpenTransaction(new HashMap<>(),
                    null,
                    null,
                    tsMs,
                    currentClock());
        }

        OpenTransaction updated = "END".equals(status)
                ? applyEnd(current, value)
                : applyDataEvent(current, value);

        if (isComplete(updated)) {
            openTransactions.delete(txId);
            // A transaction with no captured change (END with event_count 0) closes with no output and no marker.
            if (!updated.events().isEmpty()) {
                emit(txId, updated, AggregatedTransactionStatus.COMPLETE);
            }
        } else {
            openTransactions.put(txId, updated);
        }
    }

    private void emit(String txId, OpenTransaction transaction, AggregatedTransactionStatus status) {
        context().forward(new Record<>(txId, toAggregatedTransaction(
                transaction,
                status),
                transaction.tsMs()));
        emittedTransactions.put(txId, status, transaction.tsMs());
    }

    private static AggregatedEvent toAggregatedEvent(JsonNode dataEvent) {
        JsonNode source = dataEvent.get("source");
        String table = source.get("schema").asText()
                + "."
                + source.get("table").asText();
        String op = dataEvent.get("op").asText();
        JsonNode before = dataEvent.get("before");
        JsonNode after = dataEvent.get("after");
        return new AggregatedEvent(table, op, before, after);
    }

    private static List<DataCollectionItem> toDataCollections(JsonNode dataCollections) {
        List<DataCollectionItem> dataCollectionList = new ArrayList<>();
        for (JsonNode item : dataCollections) {
            dataCollectionList.add(new DataCollectionItem(item.get("data_collection").asText(),
                    item.get("event_count").asLong()));
        }
        return dataCollectionList;
    }

    private static OpenTransaction applyEnd(OpenTransaction current, JsonNode end) {
        return new OpenTransaction(current.events(),
                end.get("event_count").asLong(),
                toDataCollections(end.get("data_collections")),
                current.tsMs(),
                current.firstSeen());
    }

    private static OpenTransaction applyDataEvent(OpenTransaction current, JsonNode dataEvent) {
        AggregatedEvent event = toAggregatedEvent(dataEvent);
        long totalOrder = dataEvent.get("transaction").get("total_order").asLong();
        Map<Long, AggregatedEvent> events = new HashMap<>(current.events());
        events.put(totalOrder, event);
        return new OpenTransaction(events,
                current.expectedEventCount(),
                current.dataCollections(),
                current.tsMs(),
                current.firstSeen());
    }

    private static boolean isComplete(OpenTransaction transaction) {
        return transaction.expectedEventCount() != null
                && transaction.events().size() == transaction.expectedEventCount();
    }

    private static AggregatedTransaction toAggregatedTransaction(OpenTransaction transaction,
                                                                 AggregatedTransactionStatus status) {
        List<AggregatedEvent> orderedEvents = new ArrayList<>(new TreeMap<>(transaction.events()).values());

        return new AggregatedTransaction(status,
                transaction.tsMs(),
                transaction.expectedEventCount(),
                transaction.events().size(),
                transaction.dataCollections(),
                orderedEvents);
    }

    private static long extractTsMs(JsonNode message) {
        return message.hasNonNull("status")
                ? message.get("ts_ms").asLong()
                : message.get("source").get("ts_ms").asLong();
    }

    private void checkTimeout() {
        long clock = currentClock() + punctuationInterval.toMillis();
        timeoutClock.put(CLOCK_KEY, clock);

        List<KeyValue<String, OpenTransaction>> expiredOpenTransactions = new ArrayList<>();
        // The expired transactions are stored in a list and then processed to avoid
        // deleting entries when the store iterator is still open.
        try (KeyValueIterator<String, OpenTransaction> iterator = openTransactions.all()) {
            while (iterator.hasNext()) {
                KeyValue<String, OpenTransaction> entry = iterator.next();
                // A transaction expires when its age is greater than the timeout.
                // ">" not ">=" because the first punctuation after firstSeen adds
                // a whole interval, so ">=" could expire a transaction up to
                // one interval early.
                if (clock - entry.value.firstSeen() > timeout.toMillis()) {
                    expiredOpenTransactions.add(entry);
                }
            }
        }

        for (KeyValue<String, OpenTransaction> transaction : expiredOpenTransactions) {
            emit(transaction.key, transaction.value, AggregatedTransactionStatus.INCOMPLETE);
            openTransactions.delete(transaction.key);
        }
    }

    private long currentClock() {
        Long clock = timeoutClock.get(CLOCK_KEY);
        return clock == null ? 0L : clock;
    }
}
