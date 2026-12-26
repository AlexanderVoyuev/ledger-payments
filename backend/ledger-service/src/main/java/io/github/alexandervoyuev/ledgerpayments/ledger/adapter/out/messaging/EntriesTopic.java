package io.github.alexandervoyuev.ledgerpayments.ledger.adapter.out.messaging;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.stream.Stream;

import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.errors.TopicExistsException;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The topic {@code ledger.entries}, which keeps its events without a limit (publish-journal-entries.md Rule 6, Q9). */
@Component
class EntriesTopic {

	static final String NAME = "ledger.entries";

	private static final String NO_LIMIT = "-1";

	private static final int TIMEOUT_MILLIS = 10_000;

	private final KafkaAdmin kafka;

	private Admin openClient;

	EntriesTopic(KafkaAdmin kafka) {
		this.kafka = kafka;
	}

	/**
	 * On a schedule, so a Kafka that is down stops neither the start of the service nor its bookings. Every minute, also
	 * after it worked: the broker creates a missing topic with its defaults for the relay's next event, at the first start
	 * or after the topic was deleted, and its events would be gone after 7 days.
	 */
	@Scheduled(fixedRate = 60_000)
	void keepEventsWithoutALimit() throws Exception {
		Admin admin = client();
		createIfMissing(admin);
		admin.incrementalAlterConfigs(Map.of(new ConfigResource(ConfigResource.Type.TOPIC, NAME),
				Stream.of(TopicConfig.RETENTION_MS_CONFIG, TopicConfig.RETENTION_BYTES_CONFIG)
					.map(limit -> new AlterConfigOp(new ConfigEntry(limit, NO_LIMIT), AlterConfigOp.OpType.SET))
					.toList()))
			.all()
			.get();
	}

	/**
	 * One client for all attempts, because each new one writes its whole configuration to the log. Opened by the first
	 * attempt and not with the service, which must also start while Kafka's address is unknown.
	 */
	private synchronized Admin client() {
		if (openClient == null) {
			Map<String, Object> connection = new HashMap<>(kafka.getConfigurationProperties());
			connection.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, TIMEOUT_MILLIS);
			connection.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, TIMEOUT_MILLIS);
			openClient = Admin.create(connection);
		}
		return openClient;
	}

	@PreDestroy
	synchronized void closeClient() {
		if (openClient != null) {
			openClient.close(Duration.ZERO);
		}
	}

	/** With the broker's own number of partitions and copies. */
	private static void createIfMissing(Admin admin) throws Exception {
		try {
			admin.createTopics(List.of(new NewTopic(NAME, Optional.empty(), Optional.empty()))).all().get();
		}
		catch (ExecutionException ex) {
			if (!(ex.getCause() instanceof TopicExistsException)) {
				throw ex;
			}
		}
	}

}
