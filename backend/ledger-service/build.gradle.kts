plugins {
	id("ledgerpayments.hexagonal-service")
}

description = "Accounts, journal, postings and balances"

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
	testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server-test")
}
