// Build conventions for every service. Build settings only: services share no runtime code (ADR 1).
plugins {
	java
	id("org.springframework.boot")
	id("io.spring.dependency-management")
}

group = "io.github.alexandervoyuev"
version = "0.0.1-SNAPSHOT"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

repositories {
	mavenCentral()
}

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.jar {
	enabled = false
}

tasks.bootJar {
	archiveFileName = "${project.name}.jar"
}

tasks.withType<Test> {
	useJUnitPlatform()
}
