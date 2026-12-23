package net.bobinski.portfolio.api.domain.repository

import net.bobinski.portfolio.api.domain.model.Transaction
import java.time.LocalDate
import java.util.UUID

interface TransactionRepository {
    suspend fun list(): List<Transaction>

    /** Portfolio reads use trade dates. The journal, transfers and long-only validation use the full list. */
    suspend fun listThrough(date: LocalDate): List<Transaction> = list().filter { it.tradeDate <= date }

    suspend fun get(id: UUID): Transaction?
    suspend fun save(transaction: Transaction): Transaction
    suspend fun delete(id: UUID): Boolean
    suspend fun deleteAll()
}
