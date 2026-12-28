package io.github.alexandervoyuev.ledgerpayments.ledger.acceptance;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.ContainerNetwork;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.zaxxer.hikari.HikariDataSource;
import io.github.alexandervoyuev.ledgerpayments.ledger.KafkaTestcontainersConfiguration;
import io.github.alexandervoyuev.ledgerpayments.ledger.LedgerInvariants;
import io.github.alexandervoyuev.ledgerpayments.ledger.LedgerServiceApplication;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestClock;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestClock.MovableClock;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestTokens;
import io.github.alexandervoyuev.ledgerpayments.ledger.TestcontainersConfiguration;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.Config;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Acceptance tests for {@code docs/specs/publish-journal-entries.md}. They read {@code ledger.entries} from Kafka as a
 * downstream service would.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, KafkaTestcontainersConfiguration.class, TestTokens.class, TestClock.class })
@ExtendWith(LedgerInvariants.class)
class PublishJournalEntriesIT {

    private static final String TOPIC = "ledger.entries";

    /** Long enough for a slow build machine; the one-second target (Q2) is not a promise, so it is not asserted. */
    private static final Duration PUBLISHED_WITHIN = Duration.ofSeconds(10);

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    /** Marks an answer as the repeat of an earlier one (web-rules.md). */
    private static final String REPLAYED = "Idempotent-Replayed";

    /** The service that books and reverses transfers; it signs in as itself. */
    private static final String TRANSFERS_SERVICE = "transfers-service";

    private final MockMvcTester mvc;

    private final JsonMapper json;

    private final KafkaContainer kafka;

    private final PostgreSQLContainer postgres;

    private final DataSource dataSource;

    private final MovableClock clock;

    PublishJournalEntriesIT(@Autowired MockMvcTester mvc, @Autowired JsonMapper json, @Autowired KafkaContainer kafka,
            @Autowired PostgreSQLContainer postgres, @Autowired DataSource dataSource, @Autowired MovableClock clock) {
        this.mvc = mvc;
        this.json = json;
        this.kafka = kafka;
        this.postgres = postgres;
        this.dataSource = dataSource;
        this.clock = clock;
    }

    @Nested
    @DisplayName("Rule 1: Must publish every booked entry, and nothing that was not booked")
    class Rule1 {

        // Amounts are in minor units. Every row compares all events of its own accounts and entries, those of the bookings
        // it needs first included, so an event too many fails as a missing one does. A last booking on the same accounts
        // proves "none" without waiting: an account's events keep their order (Rule 3), so once its event has arrived,
        // anything published before it has arrived too.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(delimiter = '|', textBlock = """
                # what happens in the ledger                          | events published, one per posting
                T1 is booked                                          | Anna -5050, John +5000, FEE +50
                first money                                           | SETTLEMENT -10000, Anna +10000
                # three new ones; those of T1 stay as they are
                T1 is reversed                                        | Anna +5050, John -5000, FEE -50
                # nothing new was booked
                a transfer is refused as "insufficient funds"         | none
                `transfers-service` retries T1 and gets E1 again      | none
                """)
        void publishesOneEventPerPostingOfEveryBookedEntry(String whatHappens, String published) {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            String t1 = UUID.randomUUID().toString();
            List<Event> expected = new ArrayList<>();
            MvcTestResult e1 = null;
            if (!whatHappens.equals("first money")) {
                MvcTestResult funded = fundAnna(holders);
                expected.addAll(events(funded, "SETTLEMENT -10000, Anna +10000", holders));
                if (!whatHappens.equals("T1 is booked")) {
                    e1 = book(t1, "Anna -5050, John +5000, FEE +50", holders);
                    expected.addAll(events(e1, "Anna -5050, John +5000, FEE +50", holders));
                }
            }

            MvcTestResult response = switch (whatHappens) {
                case "T1 is booked" -> book(t1, "Anna -5050, John +5000, FEE +50", holders);
                case "first money" -> fundAnna(holders);
                case "T1 is reversed" -> reverse(t1);
                // Anna holds 49.50 EUR after T1, so another transfer of 50.00 EUR and its fee is too much.
                case "a transfer is refused as \"insufficient funds\"" ->
                    book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders);
                case "`transfers-service` retries T1 and gets E1 again" ->
                    book(t1, "Anna -5050, John +5000, FEE +50", holders);
                default -> throw new IllegalArgumentException(whatHappens);
            };

            if (!published.equals("none")) {
                assertThat(response).doesNotContainHeader(REPLAYED);
                expected.addAll(events(response, published, holders));
            }
            else if (whatHappens.startsWith("a transfer is refused")) {
                assertThat(response).hasStatus(422).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
                assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("INSUFFICIENT_FUNDS");
                assertThat(balance(holders.get("Anna"))).isEqualTo(4950L);
                assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            }
            else {
                assertThat(response).hasStatus(201).hasHeader(REPLAYED, "true");
                assertThat(body(response)).isEqualTo(body(e1));
            }
            MvcTestResult last = book(UUID.randomUUID().toString(), "Anna -2, John +1, FEE +1", holders);
            expected.addAll(events(last, "Anna -2, John +1, FEE +1", holders));
            assertThat(publishedEvents(holders, expected)).containsExactlyInAnyOrderElementsOf(expected);
        }

        // To the database, a service that stops is a lost connection. The test holds Anna's account, so the booking has
        // claimed T1 and waits for her lock, and then cuts the booking's connection. That is the "nothing is booked and
        // nothing is published" half of the example. The other half, a stop after E1 is booked, is the next test.
        @Test
        @DisplayName("The one where `ledger-service` stops in the middle of booking T1. Either E1 is booked and its three events "
                + "are published after the restart, or nothing is booked and nothing is published. Never one without the other.")
        void publishesNothingForABookingThatStoppedHalfway() throws Exception {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            List<Event> expected = new ArrayList<>(
                    events(fundAnna(holders), "SETTLEMENT -10000, Anna +10000", holders));
            String t1 = UUID.randomUUID().toString();

            MvcTestResult stopped = stopInTheMiddleOf(() -> book(t1, "Anna -5050, John +5000, FEE +50", holders),
                    holders.get("Anna"));

            assertThat(stopped).hasFailed();
            assertThat(balance(holders.get("Anna"))).isEqualTo(10000L);
            assertThat(balance(holders.get("John"))).isEqualTo(0L);
            // The retry books T1 for the first time, and only its three events are published.
            MvcTestResult retry = book(t1, "Anna -5050, John +5000, FEE +50", holders);
            assertThat(retry).doesNotContainHeader(REPLAYED);
            expected.addAll(events(retry, "Anna -5050, John +5000, FEE +50", holders));
            assertThat(publishedEvents(holders, expected)).containsExactlyInAnyOrderElementsOf(expected);
        }

        // The other half. A second copy of the service, in its own process, books T1 and is killed once it has answered. The
        // test holds the relay's lock until then, so no copy has published anything. Afterwards the events must come from a
        // copy that never saw the booking, as after a restart: here it is the one that this test runs in.
        @Test
        @DisplayName("The one where `ledger-service` stops in the middle of booking T1. Either E1 is booked and its three events "
                + "are published after the restart, or nothing is booked and nothing is published. Never one without the other. "
                + "(E1 is booked)")
        void publishesABookingOfACopyThatStoppedBeforePublishingIt(@TempDir Path logs) throws Exception {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            MvcTestResult funded = fundAnna(holders);
            List<Event> expected = new ArrayList<>(events(funded, "SETTLEMENT -10000, Anna +10000", holders));
            assertThat(messagesOf(funded, 2)).hasSize(2);
            Path log = logs.resolve("second-copy.log");
            Process secondCopy = startSecondCopy(log);

            HttpResponse<String> booked;
            try (Connection lock = dataSource.getConnection()) {
                execute(lock, "SELECT pg_advisory_lock(hashtextextended('outbox-relay:ledger.entries', 0))");
                try {
                    booked = bookAt(portOf(log), "Anna -5050, John +5000, FEE +50", holders);
                    secondCopy.destroyForcibly().waitFor(10, SECONDS);
                    assertThat(publishedNow(holders.get("Anna"))).hasSize(1);
                }
                finally {
                    execute(lock, "SELECT pg_advisory_unlock_all()");
                }
            }
            finally {
                secondCopy.destroyForcibly().waitFor(10, SECONDS);
            }

            assertThat(booked.statusCode()).isEqualTo(201);
            assertThat(balance(holders.get("Anna"))).isEqualTo(4950L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            expected.addAll(events(json.readTree(booked.body()).required("id").asString(), "Anna -5050, John +5000, FEE +50",
                    holders));
            MvcTestResult last = book(UUID.randomUUID().toString(), "Anna -2, John +1, FEE +1", holders);
            expected.addAll(events(last, "Anna -2, John +1, FEE +1", holders));
            assertThat(publishedEvents(holders, expected)).containsExactlyInAnyOrderElementsOf(expected);
        }

        // The ledger cannot know that its answer was lost. The test drops the answer, as transfers-service would after a
        // timeout, never retries, and learns the entry's id from Anna's history instead.
        @Test
        @DisplayName("Counter-example: The one where `transfers-service` never got the answer for T1, so the transfer is PENDING "
                + "there. The events of E1 are published all the same: they say what the ledger booked, whatever the "
                + "transfer's state.")
        void publishesABookingWhoseAnswerWasLost() {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            List<Event> expected = new ArrayList<>(
                    events(fundAnna(holders), "SETTLEMENT -10000, Anna +10000", holders));

            book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders);

            String e1 = newestEntryId(holders.get("Anna"));
            expected.addAll(events(e1, "Anna -5050, John +5000, FEE +50", holders));
            assertThat(publishedEvents(holders, expected)).containsExactlyInAnyOrderElementsOf(expected);
        }

        /** Cuts the database connection of {@code booking} while it waits for the lock on {@code holder}'s account. */
        private MvcTestResult stopInTheMiddleOf(Callable<MvcTestResult> booking, Holder holder) throws Exception {
            JdbcClient jdbc = JdbcClient.create(dataSource);
            try (ExecutorService caller = Executors.newSingleThreadExecutor(); Connection lock = dataSource.getConnection()) {
                lock.setAutoCommit(false);
                try {
                    int lockHolder = lockAccount(lock, holder);
                    Future<MvcTestResult> sent = caller.submit(booking);
                    int waiting = awaitSessionWaitingFor(lockHolder);
                    assertThat(jdbc.sql("SELECT pg_terminate_backend(:pid)")
                        .param("pid", waiting)
                        .query(Boolean.class)
                        .single()).isTrue();
                    return sent.get(30, SECONDS);
                }
                finally {
                    lock.rollback();
                }
            }
        }

    }

    @Nested
    @DisplayName("Rule 2: Must say in each event what moved, on which account and why")
    class Rule2 {

        // Amounts are in minor units. Every row is one of the three events of T1, booked as E1. Tests share the FEE account,
        // so its balance is counted from before T1; the balances of Anna and John start at 100.00 and 0.00 EUR.
        @ParameterizedTest(name = "{0}: {1}, {2}, balance after {3}, 1 of {4} postings, {5}")
        @CsvSource(delimiter = '|', textBlock = """
                # account | kind of account | amount | balance after | postings in the entry | kind
                Anna      | CUSTOMER        | -5050  | 4950          | 3                     | TRANSFER
                John      | CUSTOMER        | 5000   | 5000          | 3                     | TRANSFER
                FEE       | FEE             | 50     | 50            | 3                     | TRANSFER
                """)
        void saysWhatMovedOnWhichAccountAndWhy(String account, String accountKind, long amountMinor, long balanceAfterMinor,
                int postingsInEntry, String kind) {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            assertThat(fundAnna(holders)).hasStatus(201);
            long balanceBefore = account.equals("FEE") ? internalBalance(holders.get("FEE")) : 0;
            String t1 = UUID.randomUUID().toString();
            MvcTestResult e1 = book(t1, "Anna -5050, John +5000, FEE +50", holders);
            assertThat(e1).hasStatus(201);

            List<ConsumerRecord<String, String>> messages = messagesOf(e1, 3);

            assertThat(messages).hasSize(3);
            ConsumerRecord<String, String> message = messages.stream()
                    .filter(candidate -> candidate.key().equals(holders.get(account).accountId())).findFirst().orElseThrow();
            JsonNode event = json.readTree(message.value());
            assertThat(event.path("accountKind").asString()).isEqualTo(accountKind);
            assertThat(event.path("amountMinor").longValue()).isEqualTo(amountMinor);
            assertThat(event.path("currency").asString()).isEqualTo("EUR");
            assertThat(event.path("balanceAfterMinor").asLong() - balanceBefore).isEqualTo(balanceAfterMinor);
            assertThat(event.path("entryId").asString()).isEqualTo(body(e1).required("id").asString());
            assertThat(event.path("postingsInEntry").asInt()).isEqualTo(postingsInEntry);
            assertThat(event.path("kind").asString()).isEqualTo(kind);
            assertThat(event.path("transferId").asString()).isEqualTo(t1);
            // The same time the booking's answer shows.
            assertThat(Instant.parse(event.path("bookedAt").asString()))
                    .isEqualTo(Instant.parse(body(e1).required("bookedAt").asString()));
            // Each event has its own id.
            assertThat(messages.stream().map(PublishJournalEntriesIT::eventId).distinct()).hasSize(3);
            // Never who owns the account (Q4).
            assertThat(message.value()).doesNotContain(holders.get("Anna").customerId(), holders.get("John").customerId());
        }

        @Test
        @DisplayName("The one where a consumer has read two events of E1. They say the entry has 3 postings, so it knows that one "
                + "is still to come. With the third, the amounts sum to 0.00 EUR.")
        void saysHowManyPostingsTheEntryHas() {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            assertThat(fundAnna(holders)).hasStatus(201);
            MvcTestResult e1 = book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders);
            assertThat(e1).hasStatus(201);

            List<JsonNode> events = messagesOf(e1, 3).stream().map(message -> json.readTree(message.value())).toList();

            List<JsonNode> firstTwo = events.subList(0, 2);
            assertThat(firstTwo).extracting(event -> event.path("postingsInEntry").asInt()).containsExactly(3, 3);
            assertThat(firstTwo.stream().mapToLong(event -> event.path("amountMinor").longValue()).sum()).isNotEqualTo(0L);
            assertThat(events).hasSize(3);
            assertThat(events.stream().mapToLong(event -> event.path("amountMinor").longValue()).sum()).isEqualTo(0L);
        }

        @Test
        @DisplayName("Counter-example: The one where a bank officer books Anna's first money. Its two events have the kind \"first "
                + "money\" and no transfer id. As in the posting history, the officer's own request id is not shown "
                + "(`posting-history.md` Q4).")
        void showsNoTransferIdForTheFirstMoney() {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            String officerId = UUID.randomUUID().toString();
            String officersRequestId = UUID.randomUUID().toString();
            MvcTestResult funded = book(TestTokens.officerTokenFor(officerId), officersRequestId, "FIRST_MONEY",
                    "SETTLEMENT -10000, Anna +10000", holders);
            assertThat(funded).hasStatus(201);

            List<ConsumerRecord<String, String>> messages = messagesOf(funded, 2);

            assertThat(messages).extracting(ConsumerRecord::key)
                    .containsExactlyInAnyOrder(holders.get("SETTLEMENT").accountId(), holders.get("Anna").accountId());
            for (ConsumerRecord<String, String> message : messages) {
                JsonNode event = json.readTree(message.value());
                assertThat(event.path("kind").asString()).isEqualTo("FIRST_MONEY");
                assertThat(event.has("transferId")).isFalse();
                // Nor which officer booked it (Q4).
                assertThat(message.value()).doesNotContain(officersRequestId, officerId);
            }
        }

    }

    @Nested
    @DisplayName("Rule 3: Must publish each account's events in the order its balance changed")
    class Rule3 {

        // The counter-example (John's event is read before Anna's of the same entry) has no test: it says that no order is
        // promised between accounts, and a promise that is not made cannot fail.

        // A booking takes its time before it locks, and locks its accounts in the order of their ids. The test holds John's
        // account, whose id is the smaller one, so T1 has its time and waits for him without having locked Anna's account,
        // and T2 changes her balance first.
        @Test
        @DisplayName("The one where Anna holds 100.00 EUR, and T1 (Anna −10.00, John +10.00) and T2 (Anna −20.00, Maria +20.00) "
                + "arrive at the same moment. T1 has the earlier time, but T2 changes Anna's balance first. Her events come as "
                + "T2 (balance 80.00), then T1 (balance 70.00), the order of her posting history (`posting-history.md` Q1).")
        void publishesInTheOrderTheBalanceChangedNotTheOrderOfTheTimes() throws Exception {
            Map<String, Holder> holders = annaJohnMariaFeeAndSettlement();
            Holder anna = holders.get("Anna");
            MvcTestResult funded = fundAnna(holders);
            assertThat(funded).hasStatus(201);

            MvcTestResult t1;
            MvcTestResult t2;
            try (ExecutorService caller = Executors.newSingleThreadExecutor(); Connection lock = dataSource.getConnection()) {
                lock.setAutoCommit(false);
                Future<MvcTestResult> t1Sent;
                try {
                    int lockHolder = lockAccount(lock, holders.get("John"));
                    t1Sent = caller.submit(() -> book(UUID.randomUUID().toString(), "Anna -1000, John +1000", holders));
                    awaitSessionWaitingFor(lockHolder);
                    t2 = book(UUID.randomUUID().toString(), "Anna -2000, Maria +2000", holders);
                }
                finally {
                    lock.rollback();
                }
                t1 = t1Sent.get(30, SECONDS);
            }

            assertThat(t1).hasStatus(201);
            assertThat(t2).hasStatus(201);
            assertThat(Instant.parse(body(t1).required("bookedAt").asString()))
                    .isBefore(Instant.parse(body(t2).required("bookedAt").asString()));
            List<JsonNode> annasEvents = eventsOn(anna, 3);
            assertThat(annasEvents).extracting(event -> event.path("entryId").asString()).containsExactly(
                    body(funded).required("id").asString(), body(t2).required("id").asString(),
                    body(t1).required("id").asString());
            assertThat(annasEvents).extracting(event -> event.path("balanceAfterMinor").longValue())
                    .containsExactly(10000L, 8000L, 7000L);
            assertThat(annasEvents.reversed()).extracting(event -> event.path("entryId").asString())
                    .containsExactlyElementsOf(entryIdsNewestFirst(anna));
        }

        // Kafka refuses only the events of T2: their transfer id has the greatest length a caller may send, and the topic
        // takes no message that long for a while. A relay that went on to the next event would publish T1 meanwhile.
        @Test
        @DisplayName("The one where the event of T2 cannot be published at the first attempt. The event of T1 on Anna's account "
                + "waits for it, and does not overtake.")
        void neverLetsAnEventOvertakeOneThatCouldNotBePublished() throws Exception {
            Map<String, Holder> holders = annaJohnMariaFeeAndSettlement();
            Holder anna = holders.get("Anna");
            assertThat(fundAnna(holders)).hasStatus(201);
            // The topic exists, and nothing else waits, once the first money is published.
            assertThat(eventsOn(anna, 1)).hasSize(1);
            String t2 = (UUID.randomUUID() + "-").repeat(7).substring(0, 255);
            String t1 = UUID.randomUUID().toString();

            setLargestMessage("600");
            try {
                assertThat(book(t2, "Anna -2000, Maria +2000", holders)).hasStatus(201);
                assertThat(book(t1, "Anna -1000, John +1000", holders)).hasStatus(201);
                // Several runs of the relay, each of which tries T2 again.
                await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5))
                        .until(() -> publishedNow(anna).size() == 1);
            }
            finally {
                setLargestMessage("1048588");
            }

            List<JsonNode> annasEvents = eventsOn(anna, 3);
            assertThat(annasEvents.subList(1, annasEvents.size())).extracting(event -> event.path("transferId").asString())
                    .containsExactly(t2, t1);
            assertThat(annasEvents).extracting(event -> event.path("balanceAfterMinor").longValue())
                    .containsExactly(10000L, 8000L, 7000L);
        }

        // Not an example but the decision under this rule. A second copy of the service runs as its own process on the same
        // database and Kafka. Two relays that both publish send the same events twice, so with 40 transfers in a row, every
        // event must still arrive once. That another copy takes over is left to the relay's own test: from outside, nobody
        // can see which copy publishes, so this test could not tell which one to stop.
        @Test
        @DisplayName("Decided (Q5, 2026-12-25): only one relay publishes the ledger's outbox at a time")
        void publishesFromOneCopyOfTheServiceAtATime(@TempDir Path logs) throws Exception {
            Map<String, Holder> holders = annaJohnMariaFeeAndSettlement();
            Holder anna = holders.get("Anna");
            assertThat(fundAnna(holders)).hasStatus(201);
            Process secondCopy = startSecondCopy(logs.resolve("second-copy.log"));
            try {
                for (int i = 0; i < 40; i++) {
                    assertThat(book(UUID.randomUUID().toString(), "Anna -100, John +100", holders)).hasStatus(201);
                }

                List<ConsumerRecord<String, String>> annas = messages(message -> message.key().equals(anna.accountId()),
                        found -> found.stream().map(PublishJournalEntriesIT::eventId).distinct().count() >= 41);

                assertThat(secondCopy.isAlive()).isTrue();
                assertThat(annas.stream().map(PublishJournalEntriesIT::eventId).toList()).doesNotHaveDuplicates().hasSize(41);
                assertThat(annas.stream().map(message -> json.readTree(message.value()).path("balanceAfterMinor").longValue())
                        .toList()).isSortedAccordingTo(Comparator.reverseOrder()).startsWith(10000L).endsWith(6000L);
            }
            finally {
                secondCopy.destroyForcibly().waitFor(10, SECONDS);
            }
        }

        // The copy that disappears is a stand-in: a container that signs in as the service does and holds the relay's lock.
        // Cut off from its network, it can no longer answer the database, nor tell it that it stopped. While it holds the
        // lock nothing may be published: that also proves that it holds the lock the relay asks for.
        @Test
        @DisplayName("The one where the host of the copy that publishes disappears without closing its connections. Another copy "
                + "publishes the waiting events within one minute, and nobody steps in.")
        void takesOverWithinAMinuteWhenTheHostOfTheFirstCopyDisappears() {
            Map<String, Holder> holders = annaJohnMariaFeeAndSettlement();
            Holder anna = holders.get("Anna");
            assertThat(fundAnna(holders)).hasStatus(201);
            assertThat(eventsOn(anna, 1)).hasSize(1);

            try (GenericContainer<?> firstCopy = copyThatHoldsTheRelaysLock()) {
                firstCopy.start();
                awaitRelaysLockHeldByFirstCopy();
                bookWithoutBeingPublished(holders);

                cutOffFromItsNetwork(firstCopy);

                awaitTakeOverWithinAMinute(anna);
            }
        }

        // The same promise at a worse moment: PostgreSQL has just sent an answer, and nobody is left to receive it. The first
        // copy's statement waits for a lock that the test holds, so it is answered only after the copy was cut off.
        @Test
        @DisplayName("Decided (Q12, 2026-12-25): another copy takes over within one minute, even if the host of the first one "
                + "disappears while the database answers it")
        void takesOverWithinAMinuteWhenTheHostDisappearsWhileTheDatabaseAnswersIt() throws Exception {
            Map<String, Holder> holders = annaJohnMariaFeeAndSettlement();
            Holder anna = holders.get("Anna");
            assertThat(fundAnna(holders)).hasStatus(201);
            assertThat(eventsOn(anna, 1)).hasSize(1);

            try (Connection answer = dataSource.getConnection(); GenericContainer<?> firstCopy = copyThatHoldsTheRelaysLock(
                    "SELECT pg_advisory_lock(hashtextextended('test:answer', 0));")) {
                answer.setAutoCommit(false);
                int answerHolder = holdBackTheAnswer(answer);
                firstCopy.start();
                awaitRelaysLockHeldByFirstCopy();
                awaitSessionWaitingFor(answerHolder);
                bookWithoutBeingPublished(holders);

                cutOffFromItsNetwork(firstCopy);
                answer.rollback();

                awaitTakeOverWithinAMinute(anna);
            }
        }

        /** Anna sends John 10.00 EUR while the first copy holds the relay's lock: only her first money is published. */
        private void bookWithoutBeingPublished(Map<String, Holder> holders) {
            assertThat(book(UUID.randomUUID().toString(), "Anna -1000, John +1000", holders)).hasStatus(201);
            await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5))
                    .until(() -> publishedNow(holders.get("Anna")).size() == 1);
        }

        private void awaitTakeOverWithinAMinute(Holder anna) {
            await().atMost(Duration.ofMinutes(1)).pollInterval(Duration.ofSeconds(1))
                    .until(() -> publishedNow(anna).size() == 2);
        }

        /** Takes the lock that the first copy's statement waits for, and returns the id of the session that holds it. */
        private static int holdBackTheAnswer(Connection connection) throws SQLException {
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT pg_backend_pid(), pg_advisory_xact_lock(hashtextextended('test:answer', 0))");
                    ResultSet row = select.executeQuery()) {
                assertThat(row.next()).isTrue();
                return row.getInt(1);
            }
        }

        /** Its session stays open and idle after it took the lock, as the relay's does while it waits for Kafka. */
        private GenericContainer<?> copyThatHoldsTheRelaysLock() {
            return copyThatHoldsTheRelaysLock("");
        }

        /** Runs {@code nextStatement} in the session that holds the lock. */
        private GenericContainer<?> copyThatHoldsTheRelaysLock(String nextStatement) {
            String address = networksOf(postgres).values().iterator().next().getIpAddress();
            return new GenericContainer<>(postgres.getDockerImageName())
                    .withEnv(Map.of("PGHOST", address, "PGDATABASE", postgres.getDatabaseName(), "PGUSER", "ledger_app",
                            "PGPASSWORD", "ledger_app", "PGAPPNAME", "first-copy"))
                    .withCommand("sh", "-c", """
                            (echo "SELECT pg_advisory_lock(hashtextextended('outbox-relay:ledger.entries', 0)); %s"; sleep 600) | psql"""
                            .formatted(nextStatement));
        }

        private void cutOffFromItsNetwork(GenericContainer<?> container) {
            networksOf(container).keySet().forEach(network -> container.getDockerClient().disconnectFromNetworkCmd()
                    .withNetworkId(network).withContainerId(container.getContainerId()).withForce(true).exec());
        }

        /** By name. A container that names none is on the default network, as the database's is. */
        private static Map<String, ContainerNetwork> networksOf(GenericContainer<?> container) {
            return container.getDockerClient().inspectContainerCmd(container.getContainerId()).exec().getNetworkSettings()
                    .getNetworks();
        }

        private void awaitRelaysLockHeldByFirstCopy() {
            JdbcClient jdbc = JdbcClient.create(dataSource);
            await().atMost(Duration.ofSeconds(20)).until(() -> jdbc.sql("""
                    SELECT count(*) FROM pg_locks JOIN pg_stat_activity USING (pid)
                    WHERE locktype = 'advisory' AND granted AND application_name = 'first-copy'""")
                    .query(Integer.class).single() == 1);
        }

        /** The first {@code count} events or more on the holder's account, in the order they were published. */
        private List<JsonNode> eventsOn(Holder holder, int count) {
            return messages(message -> message.key().equals(holder.accountId()), found -> found.size() >= count).stream()
                    .map(message -> json.readTree(message.value())).toList();
        }

        /** The largest message, in bytes, that Kafka takes on the topic. */
        private void setLargestMessage(String bytes) throws Exception {
            try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
                admin.incrementalAlterConfigs(Map.of(new ConfigResource(ConfigResource.Type.TOPIC, TOPIC),
                        List.of(new AlterConfigOp(new ConfigEntry("max.message.bytes", bytes), AlterConfigOp.OpType.SET))))
                        .all().get(10, SECONDS);
            }
        }

    }

    @Nested
    @DisplayName("Rule 4: Must publish each event at least once, with the same id every time")
    class Rule4 {

        // The columns count the events of T1, and of T2 where there is one. Each transfer has one posting per account, so
        // more events than ids means a repeat, and as many ids as events means none. A last booking on the same accounts
        // proves that nothing more comes: a relay that did not note T1's events would send them again before it.
        @ParameterizedTest(name = "{0}: {1} on Anna''s account with {2} different ids, {3} each on John''s and FEE")
        @CsvSource(delimiter = '|', textBlock = """
                # what happens                                                       | Anna's | ids | John's, FEE's
                # the event once
                Kafka takes the event, and the relay notes it as published           | 1      | 1   | 1
                # the event twice, with the same event id and the same content; the other two were not sent before the stop
                Kafka takes the event, and `ledger-service` stops before noting it   | 2      | 1   | 1
                # other events with other ids: two transfers, not a repeat
                T2 moves the same amounts between the same accounts as T1            | 2      | 2   | 2
                """)
        void publishesEachEventAtLeastOnceWithTheSameId(String whatHappens, int annasEvents, int annasIds, int othersEvents,
                @TempDir Path logs) throws Exception {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            assertThat(fundAnna(holders)).hasStatus(201);
            Set<String> entries = new HashSet<>();

            switch (whatHappens) {
                case "Kafka takes the event, and the relay notes it as published" -> {
                    MvcTestResult e1 = bookT(holders);
                    entries.add(entryId(e1));
                    assertThat(messagesOf(e1, 3)).hasSize(3);
                }
                case "Kafka takes the event, and `ledger-service` stops before noting it" ->
                    entries.add(entryId(bookAndStopBeforeAnnasEventIsNoted(holders, logs.resolve("second-copy.log"))));
                case "T2 moves the same amounts between the same accounts as T1" -> {
                    entries.add(entryId(bookT(holders)));
                    entries.add(entryId(bookT(holders)));
                }
                default -> throw new IllegalArgumentException(whatHappens);
            }

            String last = entryId(book(UUID.randomUUID().toString(), "Anna -2, John +1, FEE +1", holders));
            List<ConsumerRecord<String, String>> read = messages(
                    message -> entries.contains(event(message).entryId()) || event(message).entryId().equals(last),
                    found -> found.stream().filter(message -> event(message).entryId().equals(last)).count() == 3);
            assertThat(read.stream().filter(message -> event(message).entryId().equals(last))).hasSize(3);
            List<ConsumerRecord<String, String>> ofTransfers = read.stream()
                    .filter(message -> entries.contains(event(message).entryId())).toList();
            List<ConsumerRecord<String, String>> annas = on(holders.get("Anna"), ofTransfers);
            assertThat(annas).hasSize(annasEvents).allSatisfy(message -> assertThat(event(message).amountMinor()).isEqualTo(-1050L));
            assertThat(annas.stream().map(PublishJournalEntriesIT::eventId).distinct()).hasSize(annasIds);
            assertThat(annas.stream().map(ConsumerRecord::value).distinct()).hasSize(annasIds);
            assertThat(on(holders.get("John"), ofTransfers)).hasSize(othersEvents)
                    .allSatisfy(message -> assertThat(event(message).amountMinor()).isEqualTo(1000L));
            assertThat(on(holders.get("FEE"), ofTransfers)).hasSize(othersEvents)
                    .allSatisfy(message -> assertThat(event(message).amountMinor()).isEqualTo(50L));
            // An id names one event: one posting of one entry.
            assertThat(ofTransfers.stream().map(PublishJournalEntriesIT::eventId).distinct()).hasSize(3 * entries.size());
        }

        /** T1, or T2 with the same amounts between the same accounts: 10.00 EUR with the fee. */
        private MvcTestResult bookT(Map<String, Holder> holders) {
            return book(UUID.randomUUID().toString(), "Anna -1050, John +1000, FEE +50", holders);
        }

        private List<ConsumerRecord<String, String>> on(Holder holder, List<ConsumerRecord<String, String>> messages) {
            return messages.stream().filter(message -> message.key().equals(holder.accountId())).toList();
        }

        /**
         * Books T1 and has a second copy of the service publish it. That copy is killed when Kafka has taken Anna's event
         * and it waits to note that, because the test holds the event's row. The test holds every database connection of
         * this copy's pool meanwhile, so that its relay cannot publish instead; it does so after the kill.
         */
        private MvcTestResult bookAndStopBeforeAnnasEventIsNoted(Map<String, Holder> holders, Path log) throws Exception {
            Holder anna = holders.get("Anna");
            Process secondCopy = startSecondCopy(log);
            List<Connection> pool = new ArrayList<>();
            try {
                Connection locks = dataSource.getConnection();
                pool.add(locks);
                execute(locks, "SELECT pg_advisory_lock(hashtextextended('outbox-relay:ledger.entries', 0))");
                MvcTestResult booked = bookT(holders);
                locks.setAutoCommit(false);
                int lockHolder = lockWaitingEventOf(locks, anna);
                takeRemainingConnections(pool);
                execute(locks, "SELECT pg_advisory_unlock_all()");

                JdbcClient jdbc = JdbcClient.create(new SingleConnectionDataSource(pool.getLast(), true));
                int publisher = awaitSessionWaitingFor(lockHolder, jdbc);
                assertThat(jdbc.sql("SELECT application_name FROM pg_stat_activity WHERE pid = :pid").param("pid", publisher)
                        .query(String.class).single()).isEqualTo("second-copy");
                assertThat(on(anna, publishedNow(anna)).stream().map(message -> event(message).entryId()))
                        .containsOnlyOnce(entryId(booked));

                secondCopy.destroyForcibly().waitFor(10, SECONDS);
                // PostgreSQL has the copy's note already and would still write it once the row is free: end that session.
                assertThat(jdbc.sql("SELECT pg_terminate_backend(:pid, 5000)").param("pid", publisher).query(Boolean.class)
                        .single()).isTrue();
                return booked;
            }
            finally {
                secondCopy.destroyForcibly().waitFor(10, SECONDS);
                if (!pool.isEmpty()) {
                    execute(pool.getFirst(), "SELECT pg_advisory_unlock_all()");
                }
                for (Connection connection : pool) {
                    // Closing rolls back what is open, and with it the lock on the row.
                    connection.close();
                }
            }
        }

        /** Locks the account's unpublished event until the transaction ends, and returns the session that holds it. */
        private int lockWaitingEventOf(Connection connection, Holder holder) throws SQLException {
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT pg_backend_pid() FROM outbox_event
                    WHERE event_key = ?::uuid AND published_at IS NULL FOR UPDATE""")) {
                select.setString(1, holder.accountId());
                try (ResultSet row = select.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    return row.getInt(1);
                }
            }
        }

    }

    @Nested
    @DisplayName("Rule 5: Must book as usual while events cannot be published")
    class Rule5 {

        // Kafka is back at once, but the pause between two attempts may have grown to 10 seconds (Q14), and the broker needs
        // a moment itself.
        private static final Duration PUBLISHED_AFTER_AN_OUTAGE_WITHIN = Duration.ofSeconds(20);

        /** Far less than the minutes a send to Kafka may take, so a booking that waited for Kafka fails. */
        private static final Duration AT_ONCE = Duration.ofSeconds(5);

        @ParameterizedTest(name = "Kafka is {0}, T1 is sent: {1}. Its events: {2}")
        @CsvSource(delimiter = '|', textBlock = """
                # Kafka  | T1 is sent                                | its events
                running  | booked                                    | published
                down     | booked, with the same answer as always    | kept, and published when Kafka is back
                """)
        void booksAsUsualWhetherKafkaRunsOrNot(String kafkaIs, String t1Is, String itsEvents) {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            assertThat(messagesOf(fundAnna(holders), 2)).hasSize(2);
            long feesBefore = internalBalance(holders.get("FEE"));

            MvcTestResult t1 = switch (kafkaIs) {
                case "running" -> bookAtOnce("Anna -5050, John +5000, FEE +50", holders);
                case "down" -> whileKafkaIsDown(() -> bookAtOnce("Anna -5050, John +5000, FEE +50", holders));
                default -> throw new IllegalArgumentException(kafkaIs);
            };

            assertThat(t1).hasStatus(201).doesNotContainHeader(REPLAYED);
            assertThat(body(t1).required("postings")).isEqualTo(json.readTree(json.writeValueAsString(List.of(
                    posting(holders.get("Anna"), -5050L, 4950L), posting(holders.get("John"), 5000L, 5000L),
                    posting(holders.get("FEE"), 50L, feesBefore + 50L)))));
            assertThat(balance(holders.get("Anna"))).isEqualTo(4950L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            assertThat(firstReadOf(t1, 3).stream().map(PublishJournalEntriesIT.this::event)).containsExactlyInAnyOrderElementsOf(
                    events(t1, "Anna -5050, John +5000, FEE +50", holders));
        }

        // The hour passes on the service's clock.
        @Test
        @DisplayName("The one where Kafka is down for an hour while Anna sends 10.00 EUR and then 20.00 EUR. Both are booked at "
                + "once. When Kafka is back, both sets of events are published without anyone stepping in, and Anna's are in order.")
        void publishesEverythingInOrderAfterAnHourWithoutKafka() {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            assertThat(messagesOf(fundAnna(holders), 2)).hasSize(2);

            List<MvcTestResult> booked = whileKafkaIsDown(() -> {
                MvcTestResult first = bookAtOnce("Anna -1000, John +1000", holders);
                clock.moveForward(Duration.ofHours(1));
                return List.of(first, bookAtOnce("Anna -2000, John +2000", holders));
            });

            MvcTestResult first = booked.getFirst();
            MvcTestResult second = booked.getLast();
            assertThat(first).hasStatus(201);
            assertThat(second).hasStatus(201);
            assertThat(balance(holders.get("Anna"))).isEqualTo(7000L);
            List<ConsumerRecord<String, String>> ofFirst = firstReadOf(first, 2);
            List<ConsumerRecord<String, String>> ofSecond = firstReadOf(second, 2);
            assertThat(ofFirst.stream().map(PublishJournalEntriesIT.this::event))
                    .containsExactlyInAnyOrderElementsOf(events(first, "Anna -1000, John +1000", holders));
            assertThat(ofSecond.stream().map(PublishJournalEntriesIT.this::event))
                    .containsExactlyInAnyOrderElementsOf(events(second, "Anna -2000, John +2000", holders));
            assertThat(withoutRepeats(publishedNow(holders.get("Anna"))).stream()
                    .map(message -> json.readTree(message.value()).path("balanceAfterMinor").longValue()))
                    .containsExactly(10000L, 9000L, 7000L);
        }

        // A second copy of the service starts, books and publishes. The one this test runs in has no database connection until
        // the events have arrived, so it cannot publish them instead.
        @Test
        @DisplayName("The one where Kafka is down when `ledger-service` starts. The service starts and books T1 as usual, and "
                + "publishes its events once Kafka is back.")
        void startsAndBooksWhileKafkaIsDownAndPublishesLater(@TempDir Path logs) throws Exception {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            assertThat(messagesOf(fundAnna(holders), 2)).hasSize(2);
            Path log = logs.resolve("second-copy.log");
            Process secondCopy = null;
            List<Connection> pool = new ArrayList<>();
            try {
                setKafkaPaused(true);
                secondCopy = startSecondCopy(log);
                takeRemainingConnections(pool);
                Instant sent = Instant.now();
                HttpResponse<String> booked = bookAt(portOf(log), "Anna -5050, John +5000, FEE +50", holders);
                assertThat(Duration.between(sent, Instant.now())).isLessThan(AT_ONCE);
                assertThat(booked.statusCode()).isEqualTo(201);
                setKafkaPaused(false);

                String e1 = json.readTree(booked.body()).required("id").asString();
                assertThat(firstReadOf(e1, 3).stream().map(PublishJournalEntriesIT.this::event))
                        .containsExactlyInAnyOrderElementsOf(events(e1, "Anna -5050, John +5000, FEE +50", holders));
            }
            finally {
                setKafkaPaused(false);
                for (Connection connection : pool) {
                    connection.close();
                }
                if (secondCopy != null) {
                    secondCopy.destroyForcibly().waitFor(10, SECONDS);
                }
            }
            assertThat(balance(holders.get("Anna"))).isEqualTo(4950L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
        }

        // To the service, a database that is down ends its sessions and takes no new ones. A last booking on the same
        // accounts proves "nothing to publish" without waiting, as in Rule 1.
        @Test
        @DisplayName("Counter-example: The one where the ledger's own database is down. Nothing is booked, so there is nothing to "
                + "publish: the outbox protects against losing Kafka, not against losing the ledger.")
        void booksAndPublishesNothingWhileTheDatabaseIsDown() throws Exception {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            MvcTestResult firstMoney = fundAnna(holders);
            List<Event> expected = new ArrayList<>(events(firstMoney, "SETTLEMENT -10000, Anna +10000", holders));
            // Otherwise the relay may lose its session between sending an event and noting it, and rightly sends it again
            // (Rule 4).
            awaitNotedAsPublished(entryId(firstMoney), 2);

            MvcTestResult refused = whileTheDatabaseIsDown(
                    () -> book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders));

            assertThat(refused).hasFailed();
            assertThat(balance(holders.get("Anna"))).isEqualTo(10000L);
            assertThat(balance(holders.get("John"))).isEqualTo(0L);
            MvcTestResult last = book(UUID.randomUUID().toString(), "Anna -2, John +1, FEE +1", holders);
            expected.addAll(events(last, "Anna -2, John +1, FEE +1", holders));
            assertThat(publishedEvents(holders, expected)).containsExactlyInAnyOrderElementsOf(expected);
        }

        // Not an example but the decisions under this rule. Kafka does not even answer here, so an alert that waits for the
        // attempt to end comes too late. The log is read as an operator's tools would, for the service's own lines only.
        @Test
        @DisplayName("Decided (Q6, Q13, 2026-12-25): an alert is raised once the oldest unpublished event is 5 minutes old: one ERROR "
                + "line, with its age and the number of waiting events. The alert ends, with one INFO line, "
                + "once no waiting event is 5 minutes old or older.")
        void alertsOnceWhenTheOldestUnpublishedEventIsFiveMinutesOld() {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            assertThat(messagesOf(fundAnna(holders), 2)).hasSize(2);
            ServiceLog log = new ServiceLog();
            try {
                MvcTestResult t1 = whileKafkaIsDown(() -> {
                    MvcTestResult booked = bookAtOnce("Anna -5050, John +5000, FEE +50", holders);
                    clock.moveForward(Duration.ofMinutes(4));
                    await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).until(() -> log.lines(Level.ERROR).isEmpty());

                    clock.moveForward(Duration.ofMinutes(1));
                    await().atMost(Duration.ofSeconds(10)).until(() -> !log.lines(Level.ERROR).isEmpty());
                    await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).until(() -> log.lines(Level.ERROR).size() == 1);
                    return booked;
                });

                assertThat(log.lines(Level.ERROR)).singleElement().asString().contains("5 minutes").contains("3 events");
                assertThat(firstReadOf(t1, 3)).hasSize(3);
                await().atMost(Duration.ofSeconds(10)).until(() -> !log.linesAfterTheAlert(Level.INFO).isEmpty());
                assertThat(log.linesAfterTheAlert(Level.INFO)).hasSize(1);
                assertThat(log.lines(Level.ERROR)).hasSize(1);
            }
            finally {
                log.stop();
            }
        }

        private MvcTestResult bookAtOnce(String postings, Map<String, Holder> holders) {
            Instant sent = Instant.now();
            MvcTestResult booked = book(UUID.randomUUID().toString(), postings, holders);
            assertThat(Duration.between(sent, Instant.now())).isLessThan(AT_ONCE);
            return booked;
        }

        private Map<String, Object> posting(Holder holder, long amountMinor, long balanceAfterMinor) {
            return Map.of("accountId", holder.accountId(), "amountMinor", amountMinor, "currency", "EUR",
                    "balanceAfterMinor", balanceAfterMinor);
        }

        /** The entry's events once {@code count} different ones have arrived. A repeat after an outage is allowed (Rule 4). */
        private List<ConsumerRecord<String, String>> firstReadOf(MvcTestResult booked, int count) {
            return firstReadOf(entryId(booked), count);
        }

        private List<ConsumerRecord<String, String>> firstReadOf(String entryId, int count) {
            return withoutRepeats(messages(message -> event(message).entryId().equals(entryId),
                    found -> withoutRepeats(found).size() >= count, PUBLISHED_AFTER_AN_OUTAGE_WITHIN));
        }

        /** The messages as a consumer handles them: it skips an event whose id it has already read. */
        private static List<ConsumerRecord<String, String>> withoutRepeats(List<ConsumerRecord<String, String>> messages) {
            Set<UUID> handled = new HashSet<>();
            return messages.stream().filter(message -> handled.add(eventId(message))).toList();
        }

        private <T> T whileTheDatabaseIsDown(Supplier<T> work) throws SQLException {
            try (Connection owner = postgres.createConnection("")) {
                JdbcClient jdbc = JdbcClient.create(new SingleConnectionDataSource(owner, true));
                jdbc.sql("ALTER ROLE ledger_app NOLOGIN").update();
                try {
                    jdbc.sql("SELECT pg_terminate_backend(pid, 5000) FROM pg_stat_activity WHERE usename = 'ledger_app'")
                            .query(Boolean.class).list();
                    return work.get();
                }
                finally {
                    jdbc.sql("ALTER ROLE ledger_app LOGIN").update();
                }
            }
        }

        /** What the service's own classes log from now on, until {@link #stop()}. */
        private static final class ServiceLog extends AppenderBase<ILoggingEvent> {

            private final Logger logger = (Logger) LoggerFactory.getLogger("io.github.alexandervoyuev.ledgerpayments.ledger");

            private final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();

            private ServiceLog() {
                setContext(logger.getLoggerContext());
                start();
                logger.addAppender(this);
            }

            @Override
            protected void append(ILoggingEvent event) {
                events.add(event);
            }

            private List<String> lines(Level level) {
                return events.stream().filter(event -> event.getLevel() == level).map(ILoggingEvent::getFormattedMessage).toList();
            }

            private List<String> linesAfterTheAlert(Level level) {
                return events.stream().dropWhile(event -> event.getLevel() != Level.ERROR)
                        .filter(event -> event.getLevel() == level).map(ILoggingEvent::getFormattedMessage).toList();
            }

            @Override
            public void stop() {
                logger.detachAppender(this);
                super.stop();
            }

        }

    }

    @Nested
    @DisplayName("Rule 6: Must keep an event until it is published, and clean it up later")
    class Rule6 {

        // The spec sets no time for the cleanup, only which events it may remove. The tests give it this long to run.
        private static final Duration CLEANED_UP_WITHIN = Duration.ofSeconds(15);

        // The days pass on the service's clock. An event that is kept looks the same as a cleanup that never ran, so the
        // first money is published more than 7 days ago in every row: once it is removed, the cleanup has run. The outbox
        // has no API, so the tests look into its table.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(delimiter = '|', textBlock = """
                # event                                  | outcome                   | T1's events in the outbox
                published 6 days ago                     | kept in the outbox        | 3
                published more than 7 days ago           | removed from the outbox   | 0
                booked 8 days ago, still not published   | kept, however old         | 3
                """)
        void removesAnEventOnlyOnceItWasPublishedMoreThanSevenDaysAgo(String event, String outcome, int inOutbox) {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            String firstMoney = entryId(fundAnna(holders));
            awaitNotedAsPublished(firstMoney, 2);

            String t1 = switch (event) {
                case "published 6 days ago" -> {
                    clock.moveForward(Duration.ofDays(1).plusSeconds(1));
                    String booked = bookT1(holders);
                    awaitNotedAsPublished(booked, 3);
                    clock.moveForward(Duration.ofDays(6));
                    awaitRemovedFromOutbox(firstMoney);
                    yield booked;
                }
                case "published more than 7 days ago" -> {
                    String booked = bookT1(holders);
                    awaitNotedAsPublished(booked, 3);
                    clock.moveForward(Duration.ofDays(7).plusSeconds(1));
                    awaitRemovedFromOutbox(firstMoney);
                    yield booked;
                }
                case "booked 8 days ago, still not published" -> whileKafkaIsDown(() -> {
                    String booked = bookT1(holders);
                    clock.moveForward(Duration.ofDays(8));
                    awaitRemovedFromOutbox(firstMoney);
                    assertThat(inOutbox(booked, "published_at IS NULL")).isEqualTo(3);
                    return booked;
                });
                default -> throw new IllegalArgumentException(event);
            };

            assertThat(inOutbox(t1, "true")).isEqualTo(inOutbox);
            // Removed or kept, each was published: the late ones too, once Kafka is back.
            assertThat(messages(message -> event(message).entryId().equals(t1),
                    found -> found.stream().map(PublishJournalEntriesIT::eventId).distinct().count() == 3,
                    Duration.ofSeconds(20)).stream().map(PublishJournalEntriesIT::eventId).distinct()).hasSize(3);
        }

        // A repeat of T1 answers with entry E1 as the journal has it, every posting included.
        @Test
        @DisplayName("Counter-example: The one where the events of T1 have been removed from the outbox. Entry E1, its postings and "
                + "Anna's history are unchanged: the outbox is a queue, and the journal is the record.")
        void changesNothingInTheJournalWhenTheEventsAreRemoved() {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            Holder anna = holders.get("Anna");
            assertThat(fundAnna(holders)).hasStatus(201);
            String t1 = UUID.randomUUID().toString();
            MvcTestResult e1 = book(t1, "Anna -5050, John +5000, FEE +50", holders);
            awaitNotedAsPublished(entryId(e1), 3);
            JsonNode historyBefore = history(anna);
            assertThat(historyBefore.required("items")).hasSize(2);

            clock.moveForward(Duration.ofDays(7).plusSeconds(1));
            awaitRemovedFromOutbox(entryId(e1));

            assertThat(history(anna)).isEqualTo(historyBefore);
            assertThat(balance(anna)).isEqualTo(4950L);
            assertThat(balance(holders.get("John"))).isEqualTo(5000L);
            MvcTestResult repeat = book(t1, "Anna -5050, John +5000, FEE +50", holders);
            assertThat(repeat).hasStatus(201).hasHeader(REPLAYED, "true");
            assertThat(body(repeat)).isEqualTo(body(e1));
        }

        // Not an example but the decision under this rule. Kafka removes events by age or by size; -1 is no limit.
        @Test
        @DisplayName("Decided (Q9, 2026-12-25): `ledger.entries` keeps its events without a limit")
        void keepsTheEventsOnTheTopicWithoutALimit() throws Exception {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            // The topic exists for certain once something is published.
            assertThat(messagesOf(fundAnna(holders), 2)).hasSize(2);

            Config config = topicConfig();
            assertThat(config.get("cleanup.policy").value()).isEqualTo("delete");
            assertThat(config.get("retention.ms").value()).isEqualTo("-1");
            assertThat(config.get("retention.bytes").value()).isEqualTo("-1");
        }

        private String bookT1(Map<String, Holder> holders) {
            return entryId(book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders));
        }

        private void awaitRemovedFromOutbox(String entryId) {
            await().atMost(CLEANED_UP_WITHIN).until(() -> inOutbox(entryId, "true") == 0);
        }

    }

    @Nested
    @DisplayName("Rule 7: Must keep the format of events readable for existing consumers")
    class Rule7 {

        // The contract as the shared `events-contract` module has it, on the classpath.
        private static final String CONTRACT = "/ledger.entries/posting-booked.v1.schema.json";

        // Every field of version 1, with a value that means something else than today's. A new meaning in the same form,
        // such as an amount before the fee, is the one change that no schema can see.
        private static final Map<String, Object> FIELDS_WITH_ANOTHER_MEANING = Map.ofEntries(
                Map.entry("type", "ENTRY_BOOKED"),
                Map.entry("version", 2),
                Map.entry("entryId", "E1"),
                Map.entry("postingsInEntry", "1 of 3"),
                Map.entry("bookedAt", 1798197330),
                Map.entry("kind", 1),
                Map.entry("transferId", 1),
                Map.entry("accountKind", 1),
                Map.entry("amountMinor", -50.50),
                Map.entry("currency", "978"),
                Map.entry("balanceAfterMinor", 49.50));

        @Test
        @DisplayName("Every event names its type and version. The format is a JSON Schema in the shared `events-contract` module "
                + "(CLAUDE.md), and every event the ledger publishes is checked against it in the tests.")
        void publishesEveryEventAsItsContractSays() {
            List<JsonNode> events = eventsOfEachKindOfBooking();

            assertThat(events).hasSize(8);
            assertThat(events).extracting(event -> event.path("type").asString()).containsOnly("POSTING_BOOKED");
            assertThat(events).extracting(event -> event.path("version").asInt()).containsOnly(1);
            assertThat(events).allSatisfy(event -> assertThat(problems(event)).isEmpty());
        }

        // The schema accepts a field it does not know, as consumers must, so only this test notices one that nobody described.
        @Test
        @DisplayName("Every field that the ledger publishes is described in the contract, so a consumer never has to guess what it "
                + "means.")
        void describesEveryFieldItPublishes() {
            List<JsonNode> events = eventsOfEachKindOfBooking();

            assertThat(events).hasSize(8);
            assertThat(events).flatExtracting(JsonNode::propertyNames).allSatisfy(field ->
                    assertThat(description(field)).as("the contract's description of %s", field).isNotBlank());
        }

        // The build refuses a change when an event with it does not fit the contract. Each change is made to an event that
        // the ledger published, and tried on its own, so a field that the contract forgot is named.
        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(delimiter = '|', textBlock = """
                # change to the event                                 | outcome
                a new optional field is added                         | allowed; existing consumers ignore it
                a field is removed or renamed, or its meaning changes | refused by the build; it needs a new version of the event
                """)
        void allowsOnlyChangesThatExistingConsumersCanRead(String change, String outcome) {
            ObjectNode event = annasEventOfT1();
            assertThat(problems(event)).isEmpty();
            Map<String, JsonNode> changed = new LinkedHashMap<>();
            if (change.equals("a new optional field is added")) {
                changed.put("valueDate added", event.deepCopy().put("valueDate", "2026-12-25"));
            }
            else {
                // A field that is in the contract but not in the list would never be tried.
                assertThat(FIELDS_WITH_ANOTHER_MEANING.keySet()).containsExactlyInAnyOrderElementsOf(fields().propertyNames());
                FIELDS_WITH_ANOTHER_MEANING.forEach((field, otherValue) -> {
                    changed.put(field + " removed", without(event, field));
                    changed.put(field + " renamed", without(event, field).set(field + "New", event.path(field)));
                    changed.put(field + " with another meaning", event.deepCopy().putPOJO(field, otherValue));
                });
            }

            List<String> refused = changed.entrySet().stream().filter(entry -> !problems(entry.getValue()).isEmpty())
                    .map(Map.Entry::getKey).toList();

            assertThat(refused).containsExactlyElementsOf(outcome.startsWith("allowed") ? List.of() : changed.keySet());
        }

        // Phase 2 is not built, so the payout is an event of T1 with its kind changed. A payout is no transfer, so it has no
        // transfer id either. The contract must also say in words that new kinds may appear, or no consumer expects them.
        @Test
        @DisplayName("Counter-example: The one where Phase 2 adds a new kind of booking, such as a payout. That is not a new "
                + "version (Q10).")
        void allowsAKindOfBookingThatConsumersDoNotKnow() {
            ObjectNode payout = without(annasEventOfT1(), "transferId").put("kind", "PAYOUT");

            assertThat(problems(payout)).isEmpty();
            assertThat(payout.path("version").asInt()).isEqualTo(1);
            assertThat(payout.path("amountMinor").longValue()).isEqualTo(-5050L);
            assertThat(payout.path("balanceAfterMinor").longValue()).isEqualTo(4950L);
            assertThat(description("kind"))
                    .contains("New kinds may appear without a new version, and a consumer must accept one it does not know");
        }

        // There is no FX account yet, so this is an event of T1 with its account's kind changed. A schema that accepts any kind
        // is not enough: a consumer learns only from the contract's own words that it must expect new ones.
        @Test
        @DisplayName("Counter-example: The one where Phase 2 books on a new kind of account, such as FX. That is not a new version "
                + "either (Q16).")
        void allowsAKindOfAccountThatConsumersDoNotKnow() {
            ObjectNode onAnFxAccount = annasEventOfT1().put("accountKind", "FX");

            assertThat(problems(onAnFxAccount)).isEmpty();
            assertThat(onAnFxAccount.path("version").asInt()).isEqualTo(1);
            assertThat(description("accountKind"))
                    .contains("New kinds may appear without a new version, and a consumer must accept one it does not know");
        }

        /** The events of every kind of booking there is: first money, T1 and its reversal. */
        private List<JsonNode> eventsOfEachKindOfBooking() {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            String t1 = UUID.randomUUID().toString();
            List<ConsumerRecord<String, String>> messages = new ArrayList<>(messagesOf(fundAnna(holders), 2));
            messages.addAll(messagesOf(book(t1, "Anna -5050, John +5000, FEE +50", holders), 3));
            messages.addAll(messagesOf(reverse(t1), 3));
            return messages.stream().map(message -> json.readTree(message.value())).toList();
        }

        private ObjectNode annasEventOfT1() {
            Map<String, Holder> holders = annaJohnFeeAndSettlement();
            assertThat(fundAnna(holders)).hasStatus(201);
            MvcTestResult e1 = book(UUID.randomUUID().toString(), "Anna -5050, John +5000, FEE +50", holders);
            assertThat(e1).hasStatus(201);
            return messagesOf(e1, 3).stream().filter(message -> message.key().equals(holders.get("Anna").accountId()))
                    .map(message -> (ObjectNode) json.readTree(message.value())).findFirst().orElseThrow();
        }

        private static ObjectNode without(ObjectNode event, String field) {
            ObjectNode changed = event.deepCopy();
            changed.remove(field);
            return changed;
        }

        /** What the contract does not accept in the event; nothing if the event fits. */
        private List<Error> problems(JsonNode event) {
            // By default the validator does not check formats, such as that of an id or a time.
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12, registry -> registry
                    .schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()))
                    .getSchema(contract(), InputFormat.JSON).validate(json.writeValueAsString(event), InputFormat.JSON);
        }

        /** What the contract says about the field, in words; empty if it says nothing. */
        private String description(String field) {
            return fields().path(field).path("description").asString("");
        }

        /** Every field that the contract has, by its name. */
        private JsonNode fields() {
            return json.readTree(contract()).required("properties");
        }

        private static String contract() {
            try (InputStream contract = PublishJournalEntriesIT.class.getResourceAsStream(CONTRACT)) {
                assertThat(contract).as("the contract %s", CONTRACT).isNotNull();
                return new String(contract.readAllBytes(), StandardCharsets.UTF_8);
            }
            catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

    }

    /** An account the test books to. A customer's has its owner; an internal one (FEE, SETTLEMENT) has none. */
    private record Holder(String customerId, String accountId) {
    }

    /** What an event says about one posting; the account is the event's key (Q1). */
    private record Event(String entryId, String accountId, long amountMinor, String currency) {
    }

    /** Locks the account until the transaction ends, and returns the id of the session that holds it. */
    private int lockAccount(Connection connection, Holder holder) throws SQLException {
        try (PreparedStatement select = connection
            .prepareStatement("SELECT pg_backend_pid() FROM account WHERE id = ?::uuid FOR UPDATE")) {
            select.setString(1, holder.accountId());
            try (ResultSet row = select.executeQuery()) {
                assertThat(row.next()).isTrue();
                return row.getInt(1);
            }
        }
    }

    /** Waits until one session waits for a lock that {@code lockHolder} holds, and returns its id. */
    private int awaitSessionWaitingFor(int lockHolder) {
        return awaitSessionWaitingFor(lockHolder, JdbcClient.create(dataSource));
    }

    /** The same, asked through {@code jdbc}. */
    private int awaitSessionWaitingFor(int lockHolder, JdbcClient jdbc) {
        return await().atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.sql("SELECT pid FROM pg_stat_activity WHERE :lockHolder = ANY(pg_blocking_pids(pid))")
                        .param("lockHolder", lockHolder)
                        .query(Integer.class)
                        .list(), pids -> pids.size() == 1)
                .getFirst();
    }

    /** What is on the topic for the holder's account at this moment. */
    private List<ConsumerRecord<String, String>> publishedNow(Holder holder) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = consumer()) {
            assertThat(assignAllPartitions(consumer)).isTrue();
            Map<TopicPartition, Long> ends = consumer.endOffsets(consumer.assignment());
            while (ends.entrySet().stream().anyMatch(end -> consumer.position(end.getKey()) < end.getValue())) {
                consumer.poll(Duration.ofMillis(100)).forEach(message -> {
                    if (message.key().equals(holder.accountId())) {
                        found.add(message);
                    }
                });
            }
        }
        return found;
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    private String entryId(MvcTestResult booked) {
        assertThat(booked).hasStatus(201);
        return body(booked).required("id").asString();
    }

    /** The relay's note that Kafka took the events, a moment after they arrive on the topic. Their age counts from it. */
    private void awaitNotedAsPublished(String entryId, int events) {
        await().atMost(PUBLISHED_WITHIN).until(() -> inOutbox(entryId, "published_at IS NOT NULL") == events);
    }

    /** How many of the entry's events are in the outbox and meet the condition. */
    private int inOutbox(String entryId, String condition) {
        return JdbcClient.create(dataSource)
                .sql("SELECT count(*) FROM outbox_event WHERE payload ->> 'entryId' = :entryId AND " + condition)
                .param("entryId", entryId).query(Integer.class).single();
    }

    /** Pauses Kafka, which keeps its port, unlike a restart: it answers nobody until it goes on. */
    private <T> T whileKafkaIsDown(Supplier<T> work) {
        try {
            setKafkaPaused(true);
            return work.get();
        }
        finally {
            setKafkaPaused(false);
        }
    }

    /** Tries again until it is so: Podman closes an idle connection, and the next command on it fails. */
    private void setKafkaPaused(boolean paused) {
        DockerClient docker = kafka.getDockerClient();
        String id = kafka.getContainerId();
        await().atMost(Duration.ofSeconds(10)).ignoreExceptions().until(() -> {
            if (docker.inspectContainerCmd(id).exec().getState().getPaused() != paused) {
                (paused ? docker.pauseContainerCmd(id) : docker.unpauseContainerCmd(id)).exec();
            }
            return docker.inspectContainerCmd(id).exec().getState().getPaused() == paused;
        });
    }

    /** Books a transfer at the copy of the service on this port, over HTTP. */
    private HttpResponse<String> bookAt(int port, String postings, Map<String, Holder> holders) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/internal/bookings"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor(TRANSFERS_SERVICE))
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(bookingBody("TRANSFER", postings, holders))).build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private static int portOf(Path log) {
        Matcher started = Pattern.compile("Tomcat started on port (\\d+)").matcher(read(log));
        assertThat(started.find()).isTrue();
        return Integer.parseInt(started.group(1));
    }

    /** Takes the rest of this copy's database connections, so that its relay cannot publish until they are closed. */
    private void takeRemainingConnections(List<Connection> pool) throws SQLException {
        while (pool.size() < dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize()) {
            pool.add(dataSource.getConnection());
        }
    }

    private Config topicConfig() throws Exception {
        ConfigResource topic = new ConfigResource(ConfigResource.Type.TOPIC, TOPIC);
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            return admin.describeConfigs(List.of(topic)).all().get(10, SECONDS).get(topic);
        }
    }

    /** Runs the service as deployed, without the test classes, on this test's database and Kafka. */
    private Process startSecondCopy(Path log) throws Exception {
        String classpath = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .filter(entry -> !entry.contains("classes/java/test") && !entry.contains("resources/test"))
                .collect(Collectors.joining(File.pathSeparator));
        Path publicKey = Files.writeString(log.resolveSibling("tokens.pem"), TestTokens.publicKeyAsPem());
        Process copy = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                classpath, LedgerServiceApplication.class.getName(), "--server.port=0",
                "--spring.datasource.url=" + postgres.getJdbcUrl(), "--spring.flyway.enabled=false",
                "--spring.datasource.hikari.data-source-properties.ApplicationName=second-copy",
                "--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers(),
                // The service would ignore the key while it knows an issuer, or where the issuer's keys are.
                "--spring.security.oauth2.resourceserver.jwt.issuer-uri=",
                "--spring.security.oauth2.resourceserver.jwt.jwk-set-uri=",
                "--spring.security.oauth2.resourceserver.jwt.public-key-location=" + publicKey.toUri())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        await().atMost(Duration.ofSeconds(60)).until(() -> {
            assertThat(copy.isAlive()).as(() -> read(log)).isTrue();
            return read(log).contains("Started LedgerServiceApplication");
        });
        return copy;
    }

    private static String read(Path log) {
        try {
            return Files.readString(log);
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Reads {@code "Anna -5050, John +5000, FEE +50"}: each holder's amount in minor units. */
    private static Map<String, Long> amounts(String text) {
        Map<String, Long> amounts = new LinkedHashMap<>();
        for (String part : text.split(", ")) {
            String[] holderAndAmount = part.trim().split(" ");
            amounts.put(holderAndAmount[0], Long.parseLong(holderAndAmount[1]));
        }
        return amounts;
    }

    /** The events expected for the entry in the answer, which must be a booked one. */
    private List<Event> events(MvcTestResult booked, String postings, Map<String, Holder> holders) {
        assertThat(booked).hasStatus(201);
        return events(body(booked).required("id").asString(), postings, holders);
    }

    /** One event for each posting named in {@code postings}, all in EUR. */
    private static List<Event> events(String entryId, String postings, Map<String, Holder> holders) {
        List<Event> events = new ArrayList<>();
        amounts(postings).forEach(
                (holder, amount) -> events.add(new Event(entryId, holders.get(holder).accountId(), amount, "EUR")));
        return events;
    }

    /**
     * Reads {@code ledger.entries} from the start until every expected event has arrived, or for as long as publishing may
     * take. Returns all events on the customers' accounts or of the expected entries, repeats included. The FEE and
     * SETTLEMENT accounts are shared with other tests, so their events count only for the expected entries.
     */
    private List<Event> publishedEvents(Map<String, Holder> holders, List<Event> expected) {
        Set<String> customerAccounts = new HashSet<>();
        holders.values().stream().filter(holder -> holder.customerId() != null)
                .forEach(holder -> customerAccounts.add(holder.accountId()));
        Set<String> entries = new HashSet<>();
        expected.forEach(event -> entries.add(event.entryId()));

        return messages(
                message -> customerAccounts.contains(message.key()) || entries.contains(event(message).entryId()),
                found -> found.stream().map(this::event).toList().containsAll(expected))
                .stream().map(this::event).toList();
    }

    /** The messages about the booked entry in the answer, once {@code count} of them have arrived. */
    private List<ConsumerRecord<String, String>> messagesOf(MvcTestResult booked, int count) {
        String entryId = body(booked).required("id").asString();
        return messages(message -> event(message).entryId().equals(entryId), found -> found.size() >= count);
    }

    /** Reads the topic from the start and keeps {@code ours}, until they are {@code complete} or time is up. */
    private List<ConsumerRecord<String, String>> messages(Predicate<ConsumerRecord<String, String>> ours,
            Predicate<List<ConsumerRecord<String, String>>> complete) {
        return messages(ours, complete, PUBLISHED_WITHIN);
    }

    /** The same, with its own time limit. */
    private List<ConsumerRecord<String, String>> messages(Predicate<ConsumerRecord<String, String>> ours,
            Predicate<List<ConsumerRecord<String, String>>> complete, Duration within) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        Instant deadline = Instant.now().plus(within);
        try (KafkaConsumer<String, String> consumer = consumer()) {
            while (!complete.test(found) && Instant.now().isBefore(deadline)) {
                if (consumer.assignment().isEmpty() && !assignAllPartitions(consumer)) {
                    continue;
                }
                for (ConsumerRecord<String, String> message : consumer.poll(Duration.ofMillis(200))) {
                    if (ours.test(message)) {
                        found.add(message);
                    }
                }
            }
        }
        return found;
    }

    private KafkaConsumer<String, String> consumer() {
        return new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false),
                new StringDeserializer(), new StringDeserializer());
    }

    /** Reads every partition from its start, or returns false while the topic does not exist. */
    private static boolean assignAllPartitions(KafkaConsumer<String, String> consumer) {
        var topic = consumer.listTopics().get(TOPIC);
        if (topic == null) {
            return false;
        }
        List<TopicPartition> partitions = topic.stream().map(info -> new TopicPartition(TOPIC, info.partition())).toList();
        consumer.assign(partitions);
        consumer.seekToBeginning(partitions);
        return true;
    }

    private Event event(ConsumerRecord<String, String> message) {
        JsonNode value = json.readTree(message.value());
        return new Event(value.required("entryId").asString(), message.key(), value.required("amountMinor").longValue(),
                value.required("currency").asString());
    }

    /** The event's own id, a Kafka header, so a consumer can skip a repeat before it reads the event. */
    private static UUID eventId(ConsumerRecord<String, String> message) {
        Header header = message.headers().lastHeader("event-id");
        assertThat(header).as("event-id header").isNotNull();
        return UUID.fromString(new String(header.value(), StandardCharsets.UTF_8));
    }

    /** Books a transfer as {@code transfers-service}, with {@code transferId} as its own id for the booking. */
    private MvcTestResult book(String transferId, String postings, Map<String, Holder> holders) {
        return book(TestTokens.serviceTokenFor(TRANSFERS_SERVICE), transferId, "TRANSFER", postings, holders);
    }

    /** The first money: a bank officer puts 100.00 EUR into Anna's account ({@code book-journal-entry.md} Rule 7). */
    private MvcTestResult fundAnna(Map<String, Holder> holders) {
        return book(TestTokens.officerTokenFor(UUID.randomUUID().toString()), UUID.randomUUID().toString(), "FIRST_MONEY",
                "SETTLEMENT -10000, Anna +10000", holders);
    }

    private String bookingBody(String kind, String postings, Map<String, Holder> holders) {
        List<Map<String, Object>> body = new ArrayList<>();
        amounts(postings).forEach((holder, amount) -> body.add(
                Map.of("accountId", holders.get(holder).accountId(), "amountMinor", amount, "currency", "EUR")));
        return json.writeValueAsString(Map.of("kind", kind, "postings", body));
    }

    private MvcTestResult book(String token, String requestId, String kind, String postings, Map<String, Holder> holders) {
        return mvc.post().uri("/internal/bookings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(IDEMPOTENCY_KEY, requestId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(bookingBody(kind, postings, holders))
                .exchange();
    }

    /** Reverses a transfer as {@code transfers-service}, by the id it was booked with ({@code reverse-journal-entry.md}). */
    private MvcTestResult reverse(String transferId) {
        return mvc.post().uri("/internal/reversals")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor(TRANSFERS_SERVICE))
                .header(IDEMPOTENCY_KEY, transferId)
                .exchange();
    }

    private Map<String, Holder> annaJohnFeeAndSettlement() {
        Map<String, Holder> holders = new LinkedHashMap<>();
        holders.put("Anna", openCustomerAccount());
        holders.put("John", openCustomerAccount());
        holders.put("FEE", new Holder(null, internalAccountId("FEE")));
        holders.put("SETTLEMENT", new Holder(null, internalAccountId("SETTLEMENT")));
        return holders;
    }

    /** The same with Maria, and with John's id before Anna's, so that a booking of both locks John's account first. */
    private Map<String, Holder> annaJohnMariaFeeAndSettlement() {
        Map<String, Holder> holders = annaJohnFeeAndSettlement();
        Holder anna = holders.get("Anna");
        Holder john = holders.get("John");
        if (anna.accountId().compareTo(john.accountId()) < 0) {
            holders.put("Anna", john);
            holders.put("John", anna);
        }
        holders.put("Maria", openCustomerAccount());
        return holders;
    }

    /** A new customer opens a EUR account through the public API ({@code open-account.md}). */
    private Holder openCustomerAccount() {
        String customerId = UUID.randomUUID().toString();
        MvcTestResult opened = mvc.post().uri("/api/v1/accounts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(customerId))
                .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"currency": "EUR"}""")
                .exchange();
        assertThat(opened).hasStatus(201);
        return new Holder(customerId, body(opened).required("id").asString());
    }

    /** Internal accounts are created by a migration; a caller finds them by kind and currency. */
    private String internalAccountId(String kind) {
        MvcTestResult response = mvc.get().uri("/internal/accounts?kind={kind}&currency=EUR", kind)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor(TRANSFERS_SERVICE))
                .exchange();
        assertThat(response).hasStatus(200);
        JsonNode items = body(response).required("items");
        assertThat(items).isNotEmpty();
        return items.get(0).required("id").asString();
    }

    /** The owner reads their own account ({@code open-account.md} Rule 4). */
    private long balance(Holder holder) {
        MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}", holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(holder.customerId()))
                .exchange();
        assertThat(response).hasStatus(200);
        return body(response).required("ledgerBalanceMinor").longValue();
    }

    /** An internal account's balance. Tests share these accounts, so compare it with the balance before the booking. */
    private long internalBalance(Holder holder) {
        MvcTestResult response = mvc.get().uri("/internal/accounts/{id}", holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.serviceTokenFor(TRANSFERS_SERVICE))
                .exchange();
        assertThat(response).hasStatus(200);
        return body(response).required("ledgerBalanceMinor").longValue();
    }

    /** The entry of the newest line in the owner's history. */
    private String newestEntryId(Holder holder) {
        return entryIdsNewestFirst(holder).getFirst();
    }

    /** The entry of every line in the owner's history ({@code posting-history.md}). */
    private List<String> entryIdsNewestFirst(Holder holder) {
        List<String> entryIds = new ArrayList<>();
        history(holder).required("items").forEach(line -> entryIds.add(line.required("entryId").asString()));
        return entryIds;
    }

    private JsonNode history(Holder holder) {
        MvcTestResult response = mvc.get().uri("/api/v1/accounts/{id}/postings", holder.accountId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.tokenFor(holder.customerId()))
                .exchange();
        assertThat(response).hasStatus(200);
        return body(response);
    }

    private JsonNode body(MvcTestResult response) {
        return json.readTree(response.getResponse().getContentAsByteArray());
    }

}
