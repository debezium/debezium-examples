package io.debezium.examples.kstreams.transactionaggregation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.state.WindowStore;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.regex.Pattern;

import static io.debezium.examples.kstreams.transactionaggregation.TransactionAggregatorTopology.EMITTED_TRANSACTIONS_STORE_NAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransactionAggregatorTopologyTest {
    private static final String INPUT_PATTERN = "dbserver1\\.(transaction|inventory\\..*)";
    private static final String OUTPUT_TOPIC = "aggregated-transactions";
    private static final Duration TIMEOUT = Duration.ofMinutes(5);
    private static final Duration MARKER_RETENTION = Duration.ofMinutes(10);
    private static final Duration PUNCTUATION_INTERVAL = Duration.ofMinutes(1);

    private static final String TRANSACTION_TOPIC = "dbserver1.transaction";
    private static final String CUSTOMERS_TOPIC = "dbserver1.inventory.customers";
    private static final String ORDERS_TOPIC = "dbserver1.inventory.orders";
    private static final String TRANSACTION_796_DIR = "/transaction-796/";
    private static final String TRANSACTION_795_DIR = "/transaction-795/";
    private static final String TRANSACTION_797_DIR = "/transaction-797/";
    private static final String TRANSACTION_798_DIR = "/transaction-798/";
    private static final String TRANSACTION_799_DIR = "/transaction-799/";
    private static final String SNAPSHOT_DIR = "/snapshot/";

    private TopologyTestDriver driver;
    private TestInputTopic<String, String> transactionInput;
    private TestInputTopic<String, String> customersInput;
    private TestInputTopic<String, String> ordersInput;
    private TestOutputTopic<String, String> aggregatedOutput;

    @BeforeEach
    void setUp() {
        driver = new TopologyTestDriver(new TransactionAggregatorTopology(Pattern.compile(INPUT_PATTERN),
                OUTPUT_TOPIC,
                TIMEOUT,
                MARKER_RETENTION,
                PUNCTUATION_INTERVAL)
                .build());

        transactionInput = driver.createInputTopic(TRANSACTION_TOPIC,
                new StringSerializer(), new StringSerializer());

        customersInput = driver.createInputTopic(CUSTOMERS_TOPIC,
                new StringSerializer(), new StringSerializer());

        ordersInput = driver.createInputTopic(ORDERS_TOPIC,
                new StringSerializer(), new StringSerializer());

        aggregatedOutput = driver.createOutputTopic(OUTPUT_TOPIC,
                new StringDeserializer(), new StringDeserializer());
    }

    @AfterEach
    void tearDown() {
        if (driver != null) {
            driver.close();
        }
    }

    @Test
    @DisplayName("Emits a complete transaction when its events arrive in order")
    void shouldEmitCompleteTransactionWhenEventsArriveInOrder() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        assertCompleteTransaction796(record);
    }

    @Test
    @DisplayName("Waits for the last event when END arrives before it")
    void shouldWaitForLastEventWhenEndArrivesFirst() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(0, aggregatedOutput.getQueueSize());

        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        assertCompleteTransaction796(record);
    }

    @Test
    @DisplayName("Accepts a data event that arrives before BEGIN")
    void shouldAcceptEventBeforeBegin() throws IOException {
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        assertCompleteTransaction796(record);
    }

    @Test
    @DisplayName("Counts a duplicated data event once")
    void shouldCountDuplicatedEventOnce() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        assertCompleteTransaction796(record);
    }

    @Test
    @DisplayName("Aggregates two interleaved transactions separately")
    void shouldAggregateInterleavedTransactions() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "03-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "04-end.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        JsonNode value = new ObjectMapper().readTree(record.value());

        assertEquals("795", record.key());
        assertEquals(1796671811570L, value.path("ts_ms").asLong());
        assertEquals(2L, value.path("received_event_count").asLong());
        assertEquals("COMPLETE", value.path("status").asText());

        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        assertCompleteTransaction796(aggregatedOutput.readRecord());
    }

    @Test
    @DisplayName("Skips a snapshot event")
    void shouldSkipSnapshotEvent() throws IOException {
        customersInput.pipeInput(readFixtureFromResource(SNAPSHOT_DIR + "customers-read.json"));

        assertEquals(0, aggregatedOutput.getQueueSize());
    }

    @Test
    @DisplayName("Emits nothing for a transaction with no captured events")
    void shouldEmitNothingForEmptyTransaction() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_797_DIR + "01-begin.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_797_DIR + "02-end.json"));

        assertEquals(0, aggregatedOutput.getQueueSize());
    }

    @Test
    @DisplayName("Skips a tombstone")
    void shouldSkipTombstone() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_798_DIR + "01-begin.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_798_DIR + "02-orders-delete.json"));
        ordersInput.pipeInput((String) null);
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_798_DIR + "03-end.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        JsonNode value = new ObjectMapper().readTree(record.value());

        assertEquals("798", record.key());
        assertEquals("COMPLETE", value.path("status").asText());
        assertEquals(1796672005487L, value.path("ts_ms").asLong());
        assertEquals(1L, value.path("received_event_count").asLong());
        assertEquals("d", value.path("events").path(0).path("op").asText());
    }

    @Test
    @DisplayName("Orders the events by total_order when they arrive out of order")
    void shouldOrderEventsByTotalOrderWhenTheyArriveOutOfOrder() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        assertCompleteTransaction796(record);
    }

    @Test
    @DisplayName("Ignores a snapshot event that arrives among the events of a transaction")
    void shouldIgnoreSnapshotEventAmongTransactionEvents() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        customersInput.pipeInput(readFixtureFromResource(SNAPSHOT_DIR + "customers-read.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        assertCompleteTransaction796(record);
    }

    @Test
    @DisplayName("Keeps the events in total_order when a transaction has ten or more events")
    void shouldKeepTotalOrderWithTenOrMoreEvents() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "01-begin.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "02-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "04-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "05-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "06-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "07-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "08-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "09-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "10-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "11-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "12-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "13-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_799_DIR + "14-end.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        JsonNode value = new ObjectMapper().readTree(aggregatedOutput.readRecord().value());

        JsonNode events = value.path("events");

        assertEquals("COMPLETE", value.path("status").asText());

        assertEquals(12, events.size());

        // Orders are inserted with quantity equal to total_order, so quantity represents the order position.
        for (int i = 0; i < events.size(); i++) {
            assertEquals(i + 1L, events.path(i).path("after").path("quantity").asLong());
        }
    }

    @Test
    @DisplayName("Refuses a marker retention that is not greater than the timeout")
    void shouldRefuseMarkerRetentionNotGreaterThanTimeout() {
        assertThrows(IllegalArgumentException.class, () -> new TransactionAggregatorTopology(
                Pattern.compile(INPUT_PATTERN),
                OUTPUT_TOPIC,
                TIMEOUT,
                TIMEOUT,
                PUNCTUATION_INTERVAL));

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> new TransactionAggregatorTopology(
                Pattern.compile(INPUT_PATTERN),
                OUTPUT_TOPIC,
                TIMEOUT,
                TIMEOUT.minusMinutes(1),
                PUNCTUATION_INTERVAL));

        assertEquals("Marker retention PT4M must be greater than the timeout PT5M", exception.getMessage());
    }

    @Test
    @DisplayName("Emits a transaction as INCOMPLETE when a data event never arrives")
    void shouldEmitIncompleteTransactionWhenDataEventNeverArrives() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(0, aggregatedOutput.getQueueSize());
        // After five punctuations the age equals the timeout,
        // which is not greater, so nothing is emitted yet.
        advanceByPunctuations(5);
        assertEquals(0, aggregatedOutput.getQueueSize());

        // The sixth punctuation makes the age greater than the timeout,
        // so the transaction expires.
        advanceByPunctuations(1);
        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        JsonNode value = new ObjectMapper().readTree(record.value());

        assertEquals("796", record.key());
        assertEquals(1793392029458L, record.timestamp());
        assertEquals(3L, value.path("expected_event_count").asLong());
        assertEquals(2L, value.path("received_event_count").asLong());
        assertEquals("INCOMPLETE", value.path("status").asText());

        JsonNode events = value.path("events");
        assertEquals(2, events.size());

        assertEquals("inventory.customers", events.path(0).path("table").asText());
        assertEquals("u", events.path(0).path("op").asText());
        assertEquals(1001L, events.path(0).path("after").path("id").asLong());

        assertEquals("inventory.orders", events.path(1).path("table").asText());
        assertEquals("c", events.path(1).path("op").asText());
        assertEquals(10007L, events.path(1).path("after").path("id").asLong());

        WindowStore<String, AggregatedTransactionStatus> emittedTransactions =
                driver.getWindowStore(EMITTED_TRANSACTIONS_STORE_NAME);
        assertEquals(AggregatedTransactionStatus.INCOMPLETE, emittedTransactions.fetch("796", 1793392029458L));
    }

    @Test
    @DisplayName("Emits a transaction as INCOMPLETE when END never arrives")
    void shouldEmitIncompleteTransactionWhenEndNeverArrives() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));

        assertEquals(0, aggregatedOutput.getQueueSize());
        // After five punctuations the age equals the timeout,
        // which is not greater, so nothing is emitted yet.
        advanceByPunctuations(5);
        assertEquals(0, aggregatedOutput.getQueueSize());

        // The sixth punctuation makes the age greater than the timeout,
        // so the transaction expires.
        advanceByPunctuations(1);
        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        JsonNode value = new ObjectMapper().readTree(record.value());

        assertEquals("796", record.key());
        assertEquals(1793392029458L, value.path("ts_ms").asLong());
        assertEquals(1793392029458L, record.timestamp());
        assertEquals(3L, value.path("received_event_count").asLong());
        assertTrue(value.path("expected_event_count").isNull());
        assertEquals("INCOMPLETE", value.path("status").asText());

        assertTrue(value.path("data_collections").isNull());

        JsonNode events = value.path("events");
        assertEquals(3, events.size());

        assertEquals("inventory.customers", events.path(0).path("table").asText());
        assertEquals("u", events.path(0).path("op").asText());
        assertEquals(1001L, events.path(0).path("after").path("id").asLong());

        assertEquals("inventory.orders", events.path(1).path("table").asText());
        assertEquals("c", events.path(1).path("op").asText());
        assertEquals(10007L, events.path(1).path("after").path("id").asLong());

        assertEquals("inventory.orders", events.path(2).path("table").asText());
        assertEquals("c", events.path(2).path("op").asText());
        assertEquals(10008L, events.path(2).path("after").path("id").asLong());
    }

    @Test
    @DisplayName("Emits a transaction as INCOMPLETE when only END arrives")
    void shouldEmitIncompleteTransactionWhenOnlyEndArrives() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(0, aggregatedOutput.getQueueSize());
        // After five punctuations the age equals the timeout,
        // which is not greater, so nothing is emitted yet.
        advanceByPunctuations(5);
        assertEquals(0, aggregatedOutput.getQueueSize());

        // The sixth punctuation makes the age greater than the timeout,
        // so the transaction expires.
        advanceByPunctuations(1);
        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();

        JsonNode value = new ObjectMapper().readTree(record.value());

        assertEquals("796", record.key());
        assertEquals(1793392029458L, value.path("ts_ms").asLong());
        assertEquals(1793392029458L, record.timestamp());
        assertEquals(0L, value.path("received_event_count").asLong());
        assertEquals(3L, value.path("expected_event_count").asLong());
        assertEquals("INCOMPLETE", value.path("status").asText());

        JsonNode dataCollectionItems = value.path("data_collections");
        assertEquals(2, dataCollectionItems.size());
        assertEquals("inventory.customers", dataCollectionItems.path(0).path("data_collection").asText());
        assertEquals(1L, dataCollectionItems.path(0).path("event_count").asLong());
        assertEquals("inventory.orders", dataCollectionItems.path(1).path("data_collection").asText());
        assertEquals(2L, dataCollectionItems.path(1).path("event_count").asLong());

        assertTrue(value.path("events").isArray());
        assertEquals(0, value.path("events").size());
    }

    @Test
    @DisplayName("Drops an event that arrives after its transaction was emitted")
    void shouldDropEventArrivingAfterItsTransactionWasEmitted() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(1, aggregatedOutput.getQueueSize());

        aggregatedOutput.readRecord();

        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));

        assertEquals(0, aggregatedOutput.getQueueSize());

        // Without the marker, the replayed event would open a new transaction, emitted here as INCOMPLETE.
        advanceByPunctuations(6);

        assertEquals(0, aggregatedOutput.getQueueSize());

        WindowStore<String, AggregatedTransactionStatus> emittedTransactions =
                driver.getWindowStore(EMITTED_TRANSACTIONS_STORE_NAME);
        assertEquals(AggregatedTransactionStatus.COMPLETE, emittedTransactions.fetch("796", 1793392029458L));
    }

    @Test
    @DisplayName("Emits a transaction as COMPLETE after the aggregator resumes from downtime")
    void shouldEmitCompleteTransactionAfterAggregatorDowntime() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        assertEquals(0, aggregatedOutput.getQueueSize());
        // Simulates the aggregator being down for 60 minutes.
        // Kafka Streams fires a single punctuation after the gap; applying
        // advanceByPunctuations(60) would expire the transaction.
        driver.advanceWallClockTime(Duration.ofHours(1));

        // Transaction should not be expired.
        assertEquals(0, aggregatedOutput.getQueueSize());

        // The missing event arrives and completes the transaction.
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));
        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();
        assertCompleteTransaction796(record);
    }

    @Test
    @DisplayName("Expires a marker once a transaction committed more than the retention later is emitted")
    void shouldExpireMarkerBySourceProgress() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        // Transaction 795 committed 38 days later than transaction 796, so more than the marker retention.
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "03-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "04-end.json"));

        // Transaction 798 committed only 3 minutes after transaction 795.
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_798_DIR + "01-begin.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_798_DIR + "02-orders-delete.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_798_DIR + "03-end.json"));

        assertEquals(3, aggregatedOutput.readRecordsToList().size());

        WindowStore<String, AggregatedTransactionStatus> emittedTransactions =
                driver.getWindowStore(EMITTED_TRANSACTIONS_STORE_NAME);

        // Marker of transaction 796 outside the marker retention, marker entry discarded.
        assertNull(emittedTransactions.fetch("796", 1793392029458L));

        assertEquals(AggregatedTransactionStatus.COMPLETE, emittedTransactions.fetch("795", 1796671811570L));

        assertEquals(AggregatedTransactionStatus.COMPLETE, emittedTransactions.fetch("798", 1796672005487L));

        // Marker of transaction 795 still inside the marker retention, event discarded.
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "03-orders-insert.json"));

        assertEquals(0, aggregatedOutput.getQueueSize());
    }

    @Test
    @DisplayName("Emits a newer transaction while an older one still waits for an event")
    void shouldEmitNewerTransactionWhileOlderOneWaits() throws IOException {
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "01-begin.json"));
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "03-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_795_DIR + "04-end.json"));

        // Only one transaction is closed: 795 (status COMPLETE), 796 missing one event.
        assertEquals(1, aggregatedOutput.getQueueSize());

        // Reads transaction 795.
        TestRecord<String, String> record = aggregatedOutput.readRecord();
        JsonNode value = new ObjectMapper().readTree(record.value());

        assertEquals("795", record.key());
        assertEquals("COMPLETE", value.path("status").asText());

        // Advances the clock past the timeout; transaction 796 is emitted as INCOMPLETE.
        advanceByPunctuations(5);
        assertEquals(0, aggregatedOutput.getQueueSize());
        advanceByPunctuations(1);
        assertEquals(1, aggregatedOutput.getQueueSize());

        // Reads transaction 796.
        record = aggregatedOutput.readRecord();
        value = new ObjectMapper().readTree(record.value());
        assertEquals("796", record.key());
        assertEquals(2L, value.path("received_event_count").asLong());
        assertEquals("INCOMPLETE", value.path("status").asText());
    }

    @Test
    @DisplayName("Emits nothing more when BEGIN arrives after its transaction was emitted")
    void shouldEmitNothingMoreWhenBeginArrivesAfterItsTransaction() throws IOException {
        customersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "02-customers-update.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "03-orders-insert.json"));
        ordersInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "04-orders-insert.json"));
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "05-end.json"));

        // Transaction 796 is closed.
        assertEquals(1, aggregatedOutput.getQueueSize());

        TestRecord<String, String> record = aggregatedOutput.readRecord();
        assertCompleteTransaction796(record);

        // The late BEGIN opens no state.
        transactionInput.pipeInput(readFixtureFromResource(TRANSACTION_796_DIR + "01-begin.json"));

        // Past the timeout. If the late BEGIN had opened a state, it would be emitted here as
        // INCOMPLETE with no events.
        advanceByPunctuations(6);

        assertEquals(0, aggregatedOutput.getQueueSize());
    }

    private static String readFixtureFromResource(String filePath) throws IOException {
        try (InputStream inputStream = TransactionAggregatorTopologyTest.class.getResourceAsStream(filePath)) {
            return new String(Objects.requireNonNull(inputStream, "Fixture " + filePath + " not found.")
                    .readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void assertCompleteTransaction796(TestRecord<String, String> record) throws IOException {
        JsonNode value = new ObjectMapper().readTree(record.value());

        assertEquals("796", record.key());
        assertEquals(1793392029458L, record.timestamp());
        assertEquals("COMPLETE", value.path("status").asText());
        assertEquals(1793392029458L, value.path("ts_ms").asLong());
        assertEquals(3L, value.path("expected_event_count").asLong());
        assertEquals(3L, value.path("received_event_count").asLong());

        JsonNode dataCollectionItems = value.path("data_collections");
        assertEquals(2, dataCollectionItems.size());
        assertEquals("inventory.customers", dataCollectionItems.path(0).path("data_collection").asText());
        assertEquals(1L, dataCollectionItems.path(0).path("event_count").asLong());
        assertEquals("inventory.orders", dataCollectionItems.path(1).path("data_collection").asText());
        assertEquals(2L, dataCollectionItems.path(1).path("event_count").asLong());

        JsonNode events = value.path("events");
        assertEquals(3, events.size());
        assertEquals("u", events.path(0).path("op").asText());
        assertEquals("inventory.customers", events.path(0).path("table").asText());
        assertEquals("c", events.path(1).path("op").asText());
        assertEquals("inventory.orders", events.path(1).path("table").asText());
        assertEquals("c", events.path(2).path("op").asText());
        assertEquals("inventory.orders", events.path(2).path("table").asText());
        assertEquals(10007L, events.path(1).path("after").path("id").asLong());
        assertEquals(10008L, events.path(2).path("after").path("id").asLong());
    }

    private void advanceByPunctuations(int numberOfPunctuations) {
        for (int i = 0; i < numberOfPunctuations; i++) {
            driver.advanceWallClockTime(PUNCTUATION_INTERVAL);
        }
    }
}
