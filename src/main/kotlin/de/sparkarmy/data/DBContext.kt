package de.sparkarmy.data

import io.github.freya022.botcommands.api.core.service.annotations.BService
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction

@BService(priority = 100)
open class DBContext(db: DatabaseSource) {
    private val database: Database = db.exposed

    suspend fun <T> doTransaction(block: suspend Transaction.() -> T): T {
        return suspendTransaction(db = database, statement = block)
    }
}
