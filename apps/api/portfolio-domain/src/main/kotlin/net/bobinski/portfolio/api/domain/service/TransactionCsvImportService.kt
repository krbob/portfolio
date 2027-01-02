package net.bobinski.portfolio.api.domain.service

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.HexFormat
import java.util.UUID
import kotlinx.serialization.json.Json
import net.bobinski.portfolio.api.domain.error.ResourceNotFoundException
import net.bobinski.portfolio.api.domain.model.Account
import net.bobinski.portfolio.api.domain.model.CsvDateFormat
import net.bobinski.portfolio.api.domain.model.CsvDecimalSeparator
import net.bobinski.portfolio.api.domain.model.CsvDelimiter
import net.bobinski.portfolio.api.domain.model.Instrument
import net.bobinski.portfolio.api.domain.model.TransactionImportProfile
import net.bobinski.portfolio.api.domain.model.TransactionType
import net.bobinski.portfolio.api.domain.repository.AccountRepository
import net.bobinski.portfolio.api.domain.repository.InstrumentRepository
import net.bobinski.portfolio.api.domain.repository.TransactionImportProfileRepository

class TransactionCsvImportService(
    private val profileRepository: TransactionImportProfileRepository,
    private val accountRepository: AccountRepository,
    private val instrumentRepository: InstrumentRepository,
    private val transactionService: TransactionService,
    private val transactionRunner: PersistenceTransactionRunner,
    private val currentRevision: suspend () -> Long
) {
    suspend fun preview(command: ImportTransactionCsvCommand): TransactionImportPreview =
        transactionRunner.inTransaction {
            val parsed = parse(command)
            val checked = if (parsed.parsedRows.isEmpty()) emptyList() else transactionService.previewImport(parsed.commands).rows
            val rows = checked.zip(parsed.parsedRows) { preview, row ->
                val entry = row.command
                preview.copy(
                    rowNumber = row.rowNumber,
                    accountName = parsed.accountNames[entry.accountId],
                    instrumentName = entry.instrumentId?.let(parsed.instrumentNames::get),
                    type = entry.type,
                    grossAmount = entry.grossAmount,
                    currency = entry.currency
                )
            }
            summarizeImportRows((rows + parsed.invalidRows).sortedBy { it.rowNumber }, parsed.token)
        }

    suspend fun import(command: ImportTransactionCsvCommand): TransactionImportResult =
        transactionService.importBatch {
            val parsed = parse(command)
            val firstInvalid = parsed.invalidRows.firstOrNull()
            require(firstInvalid == null) { firstInvalid?.message ?: "CSV import contains invalid rows." }
            TransactionBatch(parsed.commands, parsed.skipDuplicates, parsed.context)
        }

    private suspend fun resolveProfile(command: ImportTransactionCsvCommand): TransactionImportProfile {
        profileRepository.get(command.profileId)?.let { return it }
        if (command.expectedPreviewToken != null) throw CsvPreviewChangedException()
        throw ResourceNotFoundException("Transaction import profile ${command.profileId} was not found.")
    }

    private suspend fun parse(command: ImportTransactionCsvCommand): ParsedCsvImport {
        val profile = resolveProfile(command)
        val token = command.previewToken(profile, currentRevision())
        if (command.expectedPreviewToken != null && command.expectedPreviewToken != token) throw CsvPreviewChangedException()
        val rows = parseCsv(command.csv, delimiterChar(profile.delimiter))
        require(rows.size >= 2) { "CSV import requires a header row and at least one data row." }

        val headerLookup = rows.first()
            .mapIndexed { index, header -> header.trim().lowercase() to index }
            .toMap()

        val accounts = accountRepository.list()
        val instruments = instrumentRepository.list()
        val accountLookup = buildAccountLookup(accounts)
        val instrumentLookup = buildInstrumentLookup(instruments)

        val parsedRows = mutableListOf<ParsedCsvImportRow>()
        val invalidRows = mutableListOf<TransactionImportPreviewRow>()

        rows.drop(1).forEachIndexed { index, row ->
            val rowNumber = index + 2
            if (row.none { it.trim().isNotEmpty() }) {
                return@forEachIndexed
            }

            try {
                parsedRows += ParsedCsvImportRow(
                    rowNumber = rowNumber,
                    command = parseCommand(
                        row = row,
                        rowNumber = rowNumber,
                        headerLookup = headerLookup,
                        profile = profile,
                        accountLookup = accountLookup,
                        instrumentLookup = instrumentLookup
                    )
                )
            } catch (exception: IllegalArgumentException) {
                val issue = exception as? CsvRowIssue
                invalidRows += TransactionImportPreviewRow(
                    rowNumber = rowNumber,
                    status = TransactionImportRowStatus.INVALID,
                    issueCode = issue?.code,
                    issueField = issue?.field,
                    message = exception.message ?: "CSV row parsing failed."
                )
            }
        }

        require(parsedRows.isNotEmpty() || invalidRows.isNotEmpty()) { "CSV import requires at least one data row." }

        return ParsedCsvImport(
            context = TransactionImportContext(
                profileId = profile.id,
                profileName = profile.name,
                sourceFileName = command.sourceFileName?.trim()?.takeIf(String::isNotEmpty),
                sourceLabel = command.sourceLabel?.trim()?.takeIf(String::isNotEmpty)
            ),
            skipDuplicates = command.skipDuplicates ?: profile.skipDuplicatesByDefault,
            parsedRows = parsedRows,
            invalidRows = invalidRows,
            token = token,
            accountNames = accounts.associate { it.id to it.name },
            instrumentNames = instruments.associate { it.id to it.name }
        )
    }

    private fun parseCommand(
        row: List<String>,
        rowNumber: Int,
        headerLookup: Map<String, Int>,
        profile: TransactionImportProfile,
        accountLookup: Map<String, Set<UUID>>,
        instrumentLookup: Map<String, Set<UUID>>
    ): CreateTransactionCommand {
        fun valueFor(columnName: String?): String? {
            if (columnName.isNullOrBlank()) {
                return null
            }
            val index = headerLookup[columnName.trim().lowercase()]
                ?: throw CsvRowIssue("MISSING_HEADER", columnName.trim(), "Row $rowNumber: missing CSV header '${columnName.trim()}'.")
            return row.getOrNull(index)?.trim()?.takeIf(String::isNotEmpty)
        }

        fun parseDecimal(value: String?, field: String): BigDecimal? {
            if (value == null) {
                return null
            }
            val normalized = normalizeDecimal(value, profile.decimalSeparator)
            return normalized.toBigDecimalOrNull()
                ?: throw CsvRowIssue("INVALID_DECIMAL", field, "Row $rowNumber: $field must be a decimal value.")
        }

        val accountId = when (val rawAccount = valueFor(profile.headerMappings.account)) {
            null -> profile.defaults.accountId?.let(UUID::fromString)
                ?: throw CsvRowIssue("REQUIRED", "account", "Row $rowNumber: account is required.")
            else -> resolveLookup(
                rawValue = rawAccount,
                rowNumber = rowNumber,
                entityName = "account",
                lookup = accountLookup
            )
        }

        val rawType = valueFor(profile.headerMappings.type)
            ?: throw CsvRowIssue("REQUIRED", "type", "Row $rowNumber: type is required.")
        val type = try {
            TransactionType.valueOf(rawType.uppercase())
        } catch (_: IllegalArgumentException) {
            throw CsvRowIssue("UNSUPPORTED_TYPE", rawType, "Row $rowNumber: unsupported transaction type '$rawType'.")
        }

        val tradeDate = parseDate(
            value = valueFor(profile.headerMappings.tradeDate)
                ?: throw CsvRowIssue("REQUIRED", "tradeDate", "Row $rowNumber: trade date is required."),
            format = profile.dateFormat,
            rowNumber = rowNumber,
            field = "tradeDate"
        )

        val settlementDate = valueFor(profile.headerMappings.settlementDate)
            ?.let { parseDate(it, profile.dateFormat, rowNumber, "settlementDate") }
            ?: tradeDate

        val rawInstrument = valueFor(profile.headerMappings.instrument)
        val instrumentId = rawInstrument?.let { raw ->
            resolveLookup(
                rawValue = raw,
                rowNumber = rowNumber,
                entityName = "instrument",
                lookup = instrumentLookup
            )
        }

        val currency = (valueFor(profile.headerMappings.currency) ?: profile.defaults.currency)
            ?.uppercase()
            ?: throw CsvRowIssue("REQUIRED", "currency", "Row $rowNumber: currency is required.")

        return CreateTransactionCommand(
            accountId = accountId,
            instrumentId = instrumentId,
            type = type,
            tradeDate = tradeDate,
            settlementDate = settlementDate,
            quantity = parseDecimal(valueFor(profile.headerMappings.quantity), "quantity"),
            unitPrice = parseDecimal(valueFor(profile.headerMappings.unitPrice), "unitPrice"),
            grossAmount = parseDecimal(valueFor(profile.headerMappings.grossAmount), "grossAmount")
                ?: throw CsvRowIssue("REQUIRED", "grossAmount", "Row $rowNumber: grossAmount is required."),
            feeAmount = parseDecimal(valueFor(profile.headerMappings.feeAmount), "feeAmount") ?: BigDecimal.ZERO,
            taxAmount = parseDecimal(valueFor(profile.headerMappings.taxAmount), "taxAmount") ?: BigDecimal.ZERO,
            currency = currency,
            fxRateToPln = parseDecimal(valueFor(profile.headerMappings.fxRateToPln), "fxRateToPln"),
            notes = valueFor(profile.headerMappings.notes).orEmpty()
        )
    }

    private fun buildAccountLookup(accounts: List<Account>): Map<String, Set<UUID>> = buildMap<String, MutableSet<UUID>> {
        accounts.forEach { account ->
            appendLookup(account.id.toString(), account.id)
            appendLookup(account.name, account.id)
        }
    }.mapValues { (_, ids) -> ids.toSet() }

    private fun buildInstrumentLookup(instruments: List<Instrument>): Map<String, Set<UUID>> = buildMap<String, MutableSet<UUID>> {
        instruments.forEach { instrument ->
            appendLookup(instrument.id.toString(), instrument.id)
            appendLookup(instrument.name, instrument.id)
            instrument.symbol?.let { symbol -> appendLookup(symbol, instrument.id) }
        }
    }.mapValues { (_, ids) -> ids.toSet() }

    private fun MutableMap<String, MutableSet<UUID>>.appendLookup(rawKey: String, id: UUID) {
        val normalizedKey = normalizeLookupKey(rawKey)
        if (normalizedKey.isEmpty()) {
            return
        }
        getOrPut(normalizedKey) { linkedSetOf() }.add(id)
    }

    private fun resolveLookup(
        rawValue: String,
        rowNumber: Int,
        entityName: String,
        lookup: Map<String, Set<UUID>>
    ): UUID {
        val matches = lookup[normalizeLookupKey(rawValue)]
            ?: throw CsvRowIssue("UNKNOWN_REFERENCE", rawValue, "Row $rowNumber: unknown $entityName '$rawValue'.")

        return when (matches.size) {
            1 -> matches.first()
            else -> throw CsvRowIssue(
                "AMBIGUOUS_REFERENCE", rawValue,
                "Row $rowNumber: $entityName '$rawValue' is ambiguous. Use a UUID or make the value unique."
            )
        }
    }

    private fun normalizeLookupKey(value: String): String = value.trim().lowercase()

    private fun parseDate(
        value: String,
        format: CsvDateFormat,
        rowNumber: Int,
        field: String
    ): LocalDate = try {
        when (format) {
            CsvDateFormat.ISO_LOCAL_DATE -> LocalDate.parse(value)
            CsvDateFormat.DMY_DOTS -> LocalDate.parse(value, DMY_DOTS_FORMAT)
            CsvDateFormat.DMY_SLASH -> LocalDate.parse(value, DMY_SLASH_FORMAT)
            CsvDateFormat.MDY_SLASH -> LocalDate.parse(value, MDY_SLASH_FORMAT)
        }
    } catch (_: DateTimeParseException) {
        throw CsvRowIssue("INVALID_DATE", field, "Row $rowNumber: $field does not match ${format.name}.")
    }

    private fun normalizeDecimal(value: String, separator: CsvDecimalSeparator): String =
        when (separator) {
            CsvDecimalSeparator.DOT -> value.replace(",", "")
            CsvDecimalSeparator.COMMA -> value.replace(".", "").replace(',', '.')
        }

    private fun delimiterChar(delimiter: CsvDelimiter): Char = when (delimiter) {
        CsvDelimiter.COMMA -> ','
        CsvDelimiter.SEMICOLON -> ';'
        CsvDelimiter.TAB -> '\t'
    }

    private fun parseCsv(text: String, delimiter: Char): List<List<String>> {
        @Suppress("NAME_SHADOWING")
        val text = text.removePrefix("\uFEFF")
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val currentField = StringBuilder()
        var inQuotes = false
        var index = 0

        while (index < text.length) {
            val char = text[index]
            val next = text.getOrNull(index + 1)

            when {
                char == '"' && inQuotes && next == '"' -> {
                    currentField.append('"')
                    index += 1
                }

                char == '"' -> inQuotes = !inQuotes
                char == delimiter && !inQuotes -> {
                    currentRow += currentField.toString()
                    currentField.setLength(0)
                }

                char == '\n' && !inQuotes -> {
                    currentRow += currentField.toString()
                    rows += currentRow.toList()
                    currentRow.clear()
                    currentField.setLength(0)
                }

                char == '\r' && !inQuotes -> Unit
                else -> currentField.append(char)
            }

            index += 1
        }

        if (currentField.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow += currentField.toString()
            rows += currentRow.toList()
        }

        return rows
    }

    private companion object {
        val DMY_DOTS_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.uuuu")
        val DMY_SLASH_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/uuuu")
        val MDY_SLASH_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd/uuuu")
    }
}

private class CsvRowIssue(val code: String, val field: String, message: String) : IllegalArgumentException(message)

class CsvPreviewChangedException : RuntimeException("CSV input or portfolio changed. Preview the import again.")

data class ImportTransactionCsvCommand(
    val profileId: UUID,
    val csv: String,
    val skipDuplicates: Boolean? = null,
    val sourceFileName: String? = null,
    val sourceLabel: String? = null,
    val expectedPreviewToken: String? = null
)

// A versioned, unambiguous representation. SQLite increments the revision for every canonical
// write, including changes to account names or symbols used to resolve the CSV.
private fun ImportTransactionCsvCommand.previewToken(profile: TransactionImportProfile, revision: Long): String {
    val input = Json.encodeToString(
        listOf(
            "csv-v1", revision.toString(), profileId.toString(), csv, skipDuplicates?.toString(), sourceFileName, sourceLabel,
            profile.updatedAt.toString(), profile.delimiter.name, profile.dateFormat.name, profile.decimalSeparator.name,
            profile.skipDuplicatesByDefault.toString(), Json.encodeToString(profile.headerMappings), Json.encodeToString(profile.defaults)
        )
    )
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.toByteArray()))
}

private data class ParsedCsvImport(
    val context: TransactionImportContext,
    val skipDuplicates: Boolean,
    val parsedRows: List<ParsedCsvImportRow>,
    val invalidRows: List<TransactionImportPreviewRow>,
    val token: String,
    val accountNames: Map<UUID, String>,
    val instrumentNames: Map<UUID, String>
) {
    val commands get() = parsedRows.map(ParsedCsvImportRow::command)
}

private data class ParsedCsvImportRow(
    val rowNumber: Int,
    val command: CreateTransactionCommand
)
