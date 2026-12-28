package io.github.alexandervoyuev.ledgerpayments.transfers

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.jupiter.api.Test

/** Dependencies point inwards: adapter, then application, then domain (ADR 3). */
class HexagonalArchitectureTests {
    private val service =
        ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .importPackages(ROOT)

    @Test
    fun domainIsPlainKotlin() {
        check(
            classes()
                .that()
                .resideInAPackage(DOMAIN)
                .should()
                .onlyDependOnClassesThat()
                .resideInAnyPackage(DOMAIN, *LANGUAGE),
        )
    }

    @Test
    fun applicationKnowsOnlyTheDomainAndTransactions() {
        check(
            classes()
                .that()
                .resideInAPackage(APPLICATION)
                .should()
                .onlyDependOnClassesThat()
                .resideInAnyPackage(
                    APPLICATION,
                    DOMAIN,
                    *LANGUAGE,
                    "org.springframework.stereotype..",
                    "org.springframework.transaction..",
                ),
        )
    }

    @Test
    fun inboundAdaptersCallOnlyInboundPorts() {
        check(
            noClasses()
                .that()
                .resideInAPackage(INBOUND_ADAPTERS)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(OUTBOUND_ADAPTERS, "$ROOT.application.service..", "$ROOT.application.port.out.."),
        )
    }

    @Test
    fun outboundAdaptersOnlyImplementOutboundPorts() {
        check(
            noClasses()
                .that()
                .resideInAPackage(OUTBOUND_ADAPTERS)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(INBOUND_ADAPTERS, "$ROOT.application.service..", "$ROOT.application.port.in.."),
        )
    }

    private fun check(rule: ArchRule) {
        // A layer without classes yet is not a violation.
        rule.allowEmptyShould(true).check(service)
    }

    private companion object {
        const val ROOT = "io.github.alexandervoyuev.ledgerpayments.transfers"
        const val DOMAIN = "$ROOT.domain.."
        const val APPLICATION = "$ROOT.application.."
        const val INBOUND_ADAPTERS = "$ROOT.adapter.in.."
        const val OUTBOUND_ADAPTERS = "$ROOT.adapter.out.."

        /** The JDK, the Kotlin standard library and the nullability annotations the Kotlin compiler adds (ADR 7). */
        val LANGUAGE = arrayOf("java..", "kotlin..", "org.jetbrains.annotations..")
    }
}
