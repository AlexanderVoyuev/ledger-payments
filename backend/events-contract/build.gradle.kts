// The formats of the events that services publish, as JSON Schemas, one file per version. Contracts only, never code (ADR 1).
plugins {
	`java-library`
}

description = "JSON Schemas of the events on Kafka"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}
