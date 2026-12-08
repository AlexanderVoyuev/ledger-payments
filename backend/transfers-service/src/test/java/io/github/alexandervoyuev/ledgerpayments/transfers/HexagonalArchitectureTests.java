package io.github.alexandervoyuev.ledgerpayments.transfers;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

/** Dependencies point inwards: adapter, then application, then domain (ADR 3). */
class HexagonalArchitectureTests {

	private static final String ROOT = "io.github.alexandervoyuev.ledgerpayments.transfers";
	private static final String DOMAIN = ROOT + ".domain..";
	private static final String APPLICATION = ROOT + ".application..";
	private static final String INBOUND_ADAPTERS = ROOT + ".adapter.in..";
	private static final String OUTBOUND_ADAPTERS = ROOT + ".adapter.out..";

	private final JavaClasses service = new ClassFileImporter()
		.withImportOption(new ImportOption.DoNotIncludeTests())
		.importPackages(ROOT);

	@Test
	void domainIsPlainJava() {
		check(classes().that().resideInAPackage(DOMAIN)
			.should().onlyDependOnClassesThat().resideInAnyPackage(DOMAIN, "java.."));
	}

	@Test
	void applicationKnowsOnlyTheDomainAndTransactions() {
		check(classes().that().resideInAPackage(APPLICATION)
			.should().onlyDependOnClassesThat().resideInAnyPackage(APPLICATION, DOMAIN, "java..",
					"org.springframework.stereotype..", "org.springframework.transaction.."));
	}

	@Test
	void inboundAdaptersCallOnlyInboundPorts() {
		check(noClasses().that().resideInAPackage(INBOUND_ADAPTERS)
			.should().dependOnClassesThat().resideInAnyPackage(OUTBOUND_ADAPTERS,
					ROOT + ".application.service..", ROOT + ".application.port.out.."));
	}

	@Test
	void outboundAdaptersOnlyImplementOutboundPorts() {
		check(noClasses().that().resideInAPackage(OUTBOUND_ADAPTERS)
			.should().dependOnClassesThat().resideInAnyPackage(INBOUND_ADAPTERS,
					ROOT + ".application.service..", ROOT + ".application.port.in.."));
	}

	private void check(ArchRule rule) {
		// A layer without classes yet is not a violation.
		rule.allowEmptyShould(true).check(service);
	}

}
