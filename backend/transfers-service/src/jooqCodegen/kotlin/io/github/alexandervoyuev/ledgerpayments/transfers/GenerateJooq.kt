package io.github.alexandervoyuev.ledgerpayments.transfers

import org.flywaydb.core.Flyway
import org.jooq.codegen.GenerationTool
import org.jooq.codegen.KotlinGenerator
import org.jooq.meta.jaxb.Configuration
import org.jooq.meta.jaxb.Database
import org.jooq.meta.jaxb.ForcedType
import org.jooq.meta.jaxb.Generate
import org.jooq.meta.jaxb.Generator
import org.jooq.meta.jaxb.Jdbc
import org.jooq.meta.jaxb.Target
import org.jooq.meta.postgres.PostgresDatabase
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * Migrates an empty PostgreSQL with Flyway and generates the jOOQ code from it (ADR 7). Run by the `generateJooq` task
 * with the folder of the migrations and the folder to write to.
 */
fun main(args: Array<String>) {
    val (migrations, target) = args
    PostgreSQLContainer(DockerImageName.parse("postgres:18")).use { postgres ->
        postgres.start()
        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("filesystem:$migrations")
            .load()
            .migrate()
        GenerationTool.generate(configuration(postgres, target))
    }
}

private fun configuration(
    postgres: PostgreSQLContainer,
    target: String,
) = Configuration()
    .withJdbc(
        Jdbc()
            .withUrl(postgres.jdbcUrl)
            .withUser(postgres.username)
            .withPassword(postgres.password),
    ).withGenerator(
        Generator()
            .withName(KotlinGenerator::class.java.name)
            .withDatabase(
                Database()
                    .withName(PostgresDatabase::class.java.name)
                    .withInputSchema("public")
                    .withOutputSchemaToDefault(true)
                    .withExcludes("flyway_schema_history")
                    .withForcedTypes(ForcedType().withName("INSTANT").withIncludeTypes("TIMESTAMPTZ")),
            ).withGenerate(Generate().withKotlinNotNullRecordAttributes(true))
            .withTarget(
                Target()
                    .withPackageName("io.github.alexandervoyuev.ledgerpayments.transfers.adapter.out.persistence.jooq")
                    .withDirectory(target),
            ),
    )
