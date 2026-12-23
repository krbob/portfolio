package net.bobinski.portfolio.api.domain.service

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.security.MessageDigest
import net.bobinski.portfolio.api.domain.model.Account
import net.bobinski.portfolio.api.domain.model.Instrument
import net.bobinski.portfolio.api.domain.model.PortfolioTarget
import net.bobinski.portfolio.api.domain.model.PortfolioTargetPhase
import net.bobinski.portfolio.api.domain.model.Transaction
import net.bobinski.portfolio.api.domain.repository.AccountRepository
import net.bobinski.portfolio.api.domain.repository.AppPreferenceRepository
import net.bobinski.portfolio.api.domain.repository.InstrumentRepository
import net.bobinski.portfolio.api.domain.repository.PortfolioTargetRepository
import net.bobinski.portfolio.api.domain.repository.TransactionRepository
import net.bobinski.portfolio.api.marketdata.service.MarketDataSnapshotMetadata
import net.bobinski.portfolio.api.marketdata.service.MarketDataSnapshotPreferences

class PortfolioReadModelCacheDescriptorService(
    private val accountRepository: AccountRepository,
    private val appPreferenceRepository: AppPreferenceRepository,
    private val operationalStateService: OperationalStateService,
    private val instrumentRepository: InstrumentRepository,
    private val portfolioTargetRepository: PortfolioTargetRepository,
    private val transactionRepository: TransactionRepository,
    private val marketDataCacheFingerprint: String,
    private val clock: Clock
) {
    companion object {
        private const val FINGERPRINT_MODULUS = 100_000_000
        private const val HISTORY_VERSION = 15
        private const val RETURNS_VERSION = 14
    }

    suspend fun valuationDescriptor(): ReadModelCacheDescriptor = descriptor(
        cacheKey = "portfolio.valuation-snapshot",
        modelName = "VALUATION_SNAPSHOT",
        modelVersion = 2,
        includeTargets = false
    )

    suspend fun overviewDescriptor(): ReadModelCacheDescriptor = descriptor(
        cacheKey = "portfolio.overview",
        modelName = "OVERVIEW",
        modelVersion = 2,
        includeTargets = false,
        fingerprintCanonicalInputs = true
    )

    suspend fun dailyHistoryDescriptor(scope: PortfolioPerformanceScope = PortfolioPerformanceScope.ALL): ReadModelCacheDescriptor = descriptor(
        cacheKey = "portfolio.daily-history${scope.cacheSuffix()}",
        modelName = "DAILY_HISTORY",
        modelVersion = HISTORY_VERSION,
        preferenceUpdatedAt = preferenceUpdatedAt(PortfolioBenchmarkSettingsService.PREFERENCE_KEY)
    )

    suspend fun returnsDescriptor(scope: PortfolioPerformanceScope = PortfolioPerformanceScope.ALL): ReadModelCacheDescriptor = descriptor(
        cacheKey = "portfolio.returns${scope.cacheSuffix()}",
        modelName = "RETURNS",
        modelVersion = RETURNS_VERSION,
        preferenceUpdatedAt = preferenceUpdatedAt(PortfolioBenchmarkSettingsService.PREFERENCE_KEY)
    )

    suspend fun previewDescriptor(model: String, parameters: Map<String, String> = emptyMap()): ReadModelCacheDescriptor {
        val benchmark = appPreferenceRepository.get(PortfolioBenchmarkSettingsService.PREFERENCE_KEY)
        return descriptor(
            cacheKey = "portfolio.$model.preview" + parameters["scope"]?.takeUnless { it == "ALL" }?.let { ".$it" }.orEmpty(),
            modelName = "${model.substringBefore('.').replace('-', '_').uppercase()}_PREVIEW",
            modelVersion = when (model) {
                "daily-history" -> HISTORY_VERSION
                "returns" -> RETURNS_VERSION
                else -> 2
            },
            fingerprintCanonicalInputs = true,
            parameters = parameters + ("benchmarkSettings" to benchmark?.valueJson.orEmpty())
        )
    }

    private suspend fun descriptor(
        cacheKey: String,
        modelName: String,
        modelVersion: Int,
        preferenceUpdatedAt: Instant? = null,
        includeTargets: Boolean = true,
        fingerprintCanonicalInputs: Boolean = false,
        parameters: Map<String, String> = emptyMap()
    ): ReadModelCacheDescriptor {
        val accounts = accountRepository.list()
        val instruments = instrumentRepository.list()
        val targetPhases = if (includeTargets) portfolioTargetRepository.listPhases() else emptyList()
        val targets = if (includeTargets) {
            targetPhases.flatMap { phase -> phase.targets }
        } else {
            emptyList()
        }
        val today = LocalDate.now(clock)
        // A rescheduled row still carries the write revision that invalidates memoized analytics.
        // Preview contents and the input window only cover entries effective on this UTC day.
        val journal = transactionRepository.list()
        val transactions = journal.filter { it.tradeDate <= today }
        val marketDataSnapshotUpdatedAt = marketDataSnapshotCanonicalUpdatedAt()
        val canonicalRevision = maxUpdatedAt(
            accounts = accounts,
            instruments = instruments,
            targets = targets,
            targetPhases = targetPhases,
            transactions = journal,
            preferenceUpdatedAt = preferenceUpdatedAt
        )

        return ReadModelCacheDescriptor(
            cacheKey = cacheKey,
            modelName = modelName,
            modelVersion = cacheDescriptorVersion(modelVersion),
            inputsFrom = transactions.minOfOrNull(Transaction::tradeDate) ?: today,
            inputsTo = today,
            sourceUpdatedAt = listOfNotNull(canonicalRevision, marketDataSnapshotUpdatedAt).maxOrNull(),
            canonicalRevision = canonicalRevision,
            parameters = if (fingerprintCanonicalInputs) {
                // Include contents and membership, so deletes and restored timestamps
                // cannot reuse the overview of a different ledger.
                val records = accounts.sortedBy { it.id }.map { it.toString() } +
                    instruments.sortedBy { it.id }.map { it.toString() } +
                    transactions.sortedBy { it.id }.map { it.toString() } +
                    targetPhases.sortedBy { it.id }.map { it.toString() }
                val content = records.joinToString("") { "${it.length}:$it" }
                val fingerprint = MessageDigest.getInstance("SHA-256")
                    .digest(content.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                parameters + ("canonicalInputs" to fingerprint)
            } else {
                parameters.toSortedMap()
            }
        )
    }

    private suspend fun preferenceUpdatedAt(key: String): Instant? = appPreferenceRepository.get(key)?.updatedAt

    private fun cacheDescriptorVersion(baseVersion: Int): Int =
        (baseVersion * FINGERPRINT_MODULUS) + marketDataFingerprint()

    private suspend fun marketDataSnapshotCanonicalUpdatedAt(): Instant? {
        val payloads = operationalStateService.listRevisionsByPrefix(MarketDataSnapshotPreferences.PAYLOAD_KEY_PREFIX)
        if (payloads.isEmpty()) {
            return null
        }

        val metadataBySuffix = operationalStateService.listByPrefix(MarketDataSnapshotPreferences.METADATA_KEY_PREFIX)
            .associateBy(
                keySelector = { preference ->
                    preference.key.removePrefix(MarketDataSnapshotPreferences.METADATA_KEY_PREFIX)
                },
                valueTransform = { preference ->
                    operationalStateService.decodeOrNull(preference, MarketDataSnapshotMetadata.serializer())
                }
            )

        return payloads.asSequence()
            .map { (key, updatedAt) ->
                val suffix = key.removePrefix(MarketDataSnapshotPreferences.PAYLOAD_KEY_PREFIX)
                metadataBySuffix[suffix]
                    ?.canonicalUpdatedAt
                    ?.let(Instant::parse)
                    ?: updatedAt
            }
            .maxOrNull()
    }

    private fun marketDataFingerprint(): Int {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(marketDataCacheFingerprint.toByteArray(Charsets.UTF_8))
        val raw = ((digest[0].toInt() and 0xff) shl 24) or
            ((digest[1].toInt() and 0xff) shl 16) or
            ((digest[2].toInt() and 0xff) shl 8) or
            (digest[3].toInt() and 0xff)
        return raw and (FINGERPRINT_MODULUS - 1)
    }

    private fun maxUpdatedAt(
        accounts: List<Account>,
        instruments: List<Instrument>,
        targets: List<PortfolioTarget>,
        targetPhases: List<PortfolioTargetPhase>,
        transactions: List<Transaction>,
        preferenceUpdatedAt: Instant? = null,
        marketDataSnapshotUpdatedAt: Instant? = null
    ): Instant? = listOfNotNull(
        accounts.maxOfOrNull(Account::updatedAt),
        instruments.maxOfOrNull(Instrument::updatedAt),
        targets.maxOfOrNull(PortfolioTarget::updatedAt),
        targetPhases.maxOfOrNull(PortfolioTargetPhase::updatedAt),
        transactions.maxOfOrNull(Transaction::updatedAt),
        preferenceUpdatedAt,
        marketDataSnapshotUpdatedAt
    ).maxOrNull()
}

private fun PortfolioPerformanceScope.cacheSuffix(): String = if (this == PortfolioPerformanceScope.ALL) "" else ".$name"
