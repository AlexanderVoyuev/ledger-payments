package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.dockerjava.api.DockerClient;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.Config;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/** Every test has a broker of its own, so it starts without the topic, and nothing else creates or changes it. */
@Testcontainers
class EntriesTopicTest {

	private static final String TOPIC = "ledger.entries";

	@Container
	private final KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("apache/kafka-native:4.4.0"))
		.withStartupAttempts(3);

	private EntriesTopic topic;

	@BeforeEach
	void createTopicSetup() {
		topic = new EntriesTopic(new KafkaAdmin(connection()));
	}

	/** Before the broker stops: an open client would go on looking for it, and write to the log of the tests after this one. */
	@AfterEach
	void closeClient() {
		topic.closeClient();
	}

	/**
	 * A topic that the broker created with its defaults loses its events after 7 days, when the outbox has removed them
	 * too. The service takes that limit away (publish-journal-entries.md Rule 6, Q9).
	 */
	@Test
	void removesTheLimitOfATopicThatExistsAlready() throws Exception {
		try (Admin admin = Admin.create(connection())) {
			createWithKafkasDefaults(admin);

			topic.keepEventsWithoutALimit();

			awaitNoLimit(admin);
		}
	}

	/**
	 * The topic can be deleted while the service runs, for example with a local Kafka that is set up again, and the broker
	 * then creates it with its defaults for the next event. The service must not rely on having set the limit before.
	 */
	@Test
	void removesTheLimitAgainWhenTheTopicWasDeletedAndCreatedAgain() throws Exception {
		try (Admin admin = Admin.create(connection())) {
			topic.keepEventsWithoutALimit();
			awaitNoLimit(admin);
			admin.deleteTopics(List.of(TOPIC)).all().get(10, TimeUnit.SECONDS);
			createWithKafkasDefaults(admin);

			topic.keepEventsWithoutALimit();

			awaitNoLimit(admin);
		}
	}

	/**
	 * Every admin client writes its whole configuration to the log, where the operator must notice the one line of the
	 * alert (Rule 5, Q13). So the service keeps one client, which must still work after Kafka did not answer.
	 */
	@Test
	void usesOneClientForEveryAttemptAlsoAfterKafkaWasDown() throws Exception {
		Logger logger = (Logger) LoggerFactory.getLogger("org.apache.kafka");
		ListAppender<ILoggingEvent> log = new ListAppender<>();
		try (Admin admin = Admin.create(connection())) {
			log.start();
			logger.addAppender(log);
			setKafkaPaused(true);
			try {
				assertThatThrownBy(topic::keepEventsWithoutALimit).hasCauseInstanceOf(TimeoutException.class);
			}
			finally {
				setKafkaPaused(false);
			}

			topic.keepEventsWithoutALimit();
			topic.keepEventsWithoutALimit();

			awaitNoLimit(admin);
			assertThat(log.list.stream()
				.map(ILoggingEvent::getFormattedMessage)
				.filter(line -> line.startsWith("AdminClientConfig values"))).hasSize(1);
		}
		finally {
			logger.detachAppender(log);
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

	private Map<String, Object> connection() {
		return Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
	}

	private static void createWithKafkasDefaults(Admin admin) throws Exception {
		admin.createTopics(List.of(new NewTopic(TOPIC, Optional.empty(), Optional.empty())))
			.all()
			.get(10, TimeUnit.SECONDS);
		await().atMost(Duration.ofSeconds(10))
			.ignoreExceptions()
			.untilAsserted(() -> assertThat(configOf(admin).get("retention.ms").value()).isEqualTo("604800000"));
	}

	/** The broker reports a new setting a moment after it took it. */
	private static void awaitNoLimit(Admin admin) {
		await().atMost(Duration.ofSeconds(10)).ignoreExceptions().untilAsserted(() -> {
			assertThat(configOf(admin).get("retention.ms").value()).isEqualTo("-1");
			assertThat(configOf(admin).get("retention.bytes").value()).isEqualTo("-1");
		});
	}

	private static Config configOf(Admin admin) throws Exception {
		ConfigResource topic = new ConfigResource(ConfigResource.Type.TOPIC, TOPIC);
		return admin.describeConfigs(List.of(topic)).all().get(10, TimeUnit.SECONDS).get(topic);
	}

}
