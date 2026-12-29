package de.sparkarmy.data

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import de.sparkarmy.config.Config
import io.github.freya022.botcommands.api.core.db.HikariSourceSupplier
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.time.Duration.Companion.seconds

private val logger = KotlinLogging.logger { }

@BService(priority = 100)
class DatabaseSource(config: Config, databaseOverride: Database? = null) : HikariSourceSupplier {
    override val source: HikariDataSource = if (databaseOverride != null) {
        HikariDataSource(HikariConfig().apply {
            driverClassName = "org.h2.Driver"
            jdbcUrl = "jdbc:h2:mem:test;DB_CLOSE_DELAY=-1"
        })
    } else {
        HikariDataSource(HikariConfig().apply {
            driverClassName = "org.postgresql.Driver"
            val url = "jdbc:postgresql://${config.database.host}:${config.database.port}/${config.database.database}"
            jdbcUrl = url
            schema = config.database.schema
            username = config.database.username
            password = config.database.password

            maximumPoolSize = 2
            leakDetectionThreshold = 10.seconds.inWholeMilliseconds
        })
    }

    val exposed: Database

    init {
        if (databaseOverride != null) {
            exposed = databaseOverride
            logger.info { "Created overridden database source" }
        } else {
            createFlyway("bc", "bc_database_scripts").migrate()
            createFlyway(config.database.schema, "db/migration").migrate()
            exposed = Database.connect(source)
            logger.info { "Created database source" }
        }
    }

    private fun createFlyway(schema: String, scriptsLocation: String): Flyway = Flyway.configure()
        .dataSource(source)
        .schemas(schema)
        .locations(scriptsLocation)
        .validateMigrationNaming(true)
        .loggers("slf4j")
        .load()
}
