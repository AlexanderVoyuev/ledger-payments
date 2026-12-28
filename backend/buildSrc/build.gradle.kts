plugins {
	`kotlin-dsl`
}

repositories {
	gradlePluginPortal()
	mavenCentral()
}

dependencies {
	implementation("dev.detekt:detekt-gradle-plugin:2.0.0-alpha.7")
	implementation("org.springframework.boot:spring-boot-gradle-plugin:4.2.0")
	implementation("io.spring.gradle:dependency-management-plugin:1.1.7")
	// The Kotlin version that Spring Boot 4.2.0 manages.
	implementation("org.jetbrains.kotlin:kotlin-allopen:2.4.21")
	implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
	implementation("org.jetbrains.kotlinx:kover-gradle-plugin:0.9.11")
	implementation("org.jlleitschuh.gradle:ktlint-gradle:15.0.1")
}
