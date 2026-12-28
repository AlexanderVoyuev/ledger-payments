plugins {
	id("ledgerpayments.service")
}

description = "Single public entry point: routes /api/v1 to the owning service"

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
	implementation("org.springframework.cloud:spring-cloud-starter-gateway-server-webmvc")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.wiremock:wiremock-standalone:3.13.3")
}

dependencyManagement {
	imports {
		mavenBom("org.springframework.cloud:spring-cloud-dependencies:2026.0.0")
	}
}

tasks.test {
	// SignInIT runs against this setup, so a change to it must run the tests again.
	inputs.file("../keycloak/ledger-payments-realm.json").withPathSensitivity(PathSensitivity.NONE)
}
