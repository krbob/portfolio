package net.bobinski.portfolio.api.dependency

import net.bobinski.portfolio.api.marketdata.client.StockAnalystRequestLimiter
import net.bobinski.portfolio.api.auth.config.AuthConfig
import net.bobinski.portfolio.api.backup.config.BackupConfig
import net.bobinski.portfolio.api.domain.repository.AppPreferenceRepository
import net.bobinski.portfolio.api.config.AppJsonFactory
import net.bobinski.portfolio.api.domain.repository.AccountRepository
import net.bobinski.portfolio.api.domain.repository.AuditEventRepository
import net.bobinski.portfolio.api.domain.repository.InstrumentRepository
import net.bobinski.portfolio.api.domain.repository.OperationalStateRepository
import net.bobinski.portfolio.api.domain.repository.PortfolioTargetRepository
import net.bobinski.portfolio.api.domain.repository.ReadModelCacheRepository
import net.bobinski.portfolio.api.domain.repository.TransactionRepository
import net.bobinski.portfolio.api.domain.repository.TransactionImportProfileRepository
import net.bobinski.portfolio.api.domain.service.AccountService
import net.bobinski.portfolio.api.domain.service.AppPreferenceService
import net.bobinski.portfolio.api.domain.service.AuditLogService
import net.bobinski.portfolio.api.domain.service.BackupChangeStateRepository
import net.bobinski.portfolio.api.domain.service.InstrumentService
import net.bobinski.portfolio.api.domain.service.OperationalStateService
import net.bobinski.portfolio.api.domain.service.PortfolioAllocationService
import net.bobinski.portfolio.api.domain.service.PortfolioBackupService
import net.bobinski.portfolio.api.domain.service.PortfolioBenchmarkSettingsService
import net.bobinski.portfolio.api.domain.service.PortfolioHistoryService
import net.bobinski.portfolio.api.domain.service.PortfolioReadModelService
import net.bobinski.portfolio.api.domain.service.PortfolioReadModelCacheDescriptorService
import net.bobinski.portfolio.api.domain.service.PortfolioRebalancingSettingsService
import net.bobinski.portfolio.api.domain.service.PortfolioReturnsService
import net.bobinski.portfolio.api.domain.service.PortfolioTargetService
import net.bobinski.portfolio.api.domain.service.PortfolioTransferService
import net.bobinski.portfolio.api.domain.service.PortfolioWithdrawalPlanningService
import net.bobinski.portfolio.api.domain.service.PortfolioWithdrawalService
import net.bobinski.portfolio.api.domain.service.PortfolioWithdrawalSettingsService
import net.bobinski.portfolio.api.domain.service.PersistenceTransactionRunner
import net.bobinski.portfolio.api.domain.service.ReadModelCacheService
import net.bobinski.portfolio.api.domain.service.ReadModelComputationCoordinator
import net.bobinski.portfolio.api.readmodel.ReadModelSnapshotService
import net.bobinski.portfolio.api.readmodel.PortfolioOverviewSnapshotService
import net.bobinski.portfolio.api.domain.service.TransactionFxConversionService
import net.bobinski.portfolio.api.domain.service.TransactionCsvImportService
import net.bobinski.portfolio.api.domain.service.TransactionImportProfileService
import net.bobinski.portfolio.api.domain.service.TransactionService
import net.bobinski.portfolio.api.marketdata.client.BlsCpiClient
import net.bobinski.portfolio.api.marketdata.service.UsInflationAdjustmentProvider
import net.bobinski.portfolio.api.marketdata.client.EdoCalculatorClient
import net.bobinski.portfolio.api.marketdata.service.EdoSeriesCatalogService
import net.bobinski.portfolio.api.marketdata.client.GoldApiClient
import net.bobinski.portfolio.api.marketdata.client.StockAnalystClient
import net.bobinski.portfolio.api.marketdata.client.UpstreamTimeoutBudgets
import net.bobinski.portfolio.api.marketdata.config.MarketDataConfig
import net.bobinski.portfolio.api.marketdata.config.MarketDataRecheckConfig
import net.bobinski.portfolio.api.marketdata.service.CurrentInstrumentValuationProvider
import net.bobinski.portfolio.api.marketdata.service.EdoLotValuationProvider
import net.bobinski.portfolio.api.marketdata.service.FxRateHistoryProvider
import net.bobinski.portfolio.api.marketdata.service.HistoricalInstrumentValuationProvider
import net.bobinski.portfolio.api.marketdata.service.InflationAdjustmentProvider
import net.bobinski.portfolio.api.marketdata.service.MarketDataFailureAuditService
import net.bobinski.portfolio.api.marketdata.service.MarketDataRecheckService
import net.bobinski.portfolio.api.marketdata.service.MarketDataSnapshotCacheService
import net.bobinski.portfolio.api.marketdata.service.ReferenceSeriesProvider
import net.bobinski.portfolio.api.marketdata.service.RemoteEdoLotValuationProvider
import net.bobinski.portfolio.api.marketdata.service.RemoteHistoricalInstrumentValuationProvider
import net.bobinski.portfolio.api.marketdata.service.RemoteCurrentInstrumentValuationProvider
import net.bobinski.portfolio.api.marketdata.service.RemoteFxRateHistoryProvider
import net.bobinski.portfolio.api.marketdata.service.RemoteInflationAdjustmentProvider
import net.bobinski.portfolio.api.marketdata.service.RemoteReferenceSeriesProvider
import net.bobinski.portfolio.api.marketdata.service.RemoteValuationProbeService
import net.bobinski.portfolio.api.domain.service.ValuationProbeService
import net.bobinski.portfolio.api.notification.PortfolioAlertService
import net.bobinski.portfolio.api.notification.PortfolioAlertSettingsService
import net.bobinski.portfolio.api.notification.PortfolioPushNotifier
import net.bobinski.portfolio.api.notification.WebPushNotificationService
import net.bobinski.portfolio.api.notification.WebPushSubscriptionRepository
import net.bobinski.portfolio.api.notification.config.PortfolioAlertConfig
import net.bobinski.portfolio.api.persistence.config.PersistenceConfig
import net.bobinski.portfolio.api.persistence.db.PersistenceResources
import net.bobinski.portfolio.api.readmodel.ReadModelRefreshService
import net.bobinski.portfolio.api.readmodel.config.ReadModelRefreshConfig
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryAuditEventRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryAccountRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryAppPreferenceRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryBackupChangeStateRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryInstrumentRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryOperationalStateRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryPortfolioTargetRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryReadModelCacheRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryTransactionRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryTransactionImportProfileRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryWebPushSubscriptionRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcAuditEventRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcAccountRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcAppPreferenceRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcBackupChangeStateRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcInstrumentRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcOperationalStateRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcConnectionManager
import net.bobinski.portfolio.api.persistence.jdbc.JdbcPortfolioTargetRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcReadModelCacheRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcTransactionRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcTransactionImportProfileRepository
import net.bobinski.portfolio.api.persistence.jdbc.JdbcWebPushSubscriptionRepository
import net.bobinski.portfolio.api.system.SystemReadinessService
import java.net.http.HttpClient
import org.koin.dsl.module
import java.time.Clock
import net.bobinski.portfolio.api.monitoring.PortfolioMetrics
import net.bobinski.portfolio.api.monitoring.PortfolioMetricsService
import javax.sql.DataSource
import kotlinx.serialization.json.Json

@Suppress("LongMethod")
fun appModule(
    config: PersistenceConfig,
    marketDataConfig: MarketDataConfig,
    marketDataRecheckConfig: MarketDataRecheckConfig,
    backupConfig: BackupConfig,
    readModelRefreshConfig: ReadModelRefreshConfig,
    authConfig: AuthConfig,
    alertConfig: PortfolioAlertConfig,
    repositoryBindingMode: RepositoryBindingMode = RepositoryBindingMode.SQLITE_RUNTIME
) = module {
    single<Clock> { Clock.systemUTC() }
    single { PortfolioMetrics() }
    single { PortfolioMetricsService(metrics = get(), snapshots = get(), cache = get(), refresh = get()) }
    single { config }
    single { marketDataConfig }
    single { marketDataRecheckConfig }
    single { backupConfig }
    single { readModelRefreshConfig }
    single { authConfig }
    single { alertConfig }
    single<Json> { AppJsonFactory.create() }
    single<HttpClient> {
        HttpClient.newBuilder()
            .connectTimeout(UpstreamTimeoutBudgets.CONNECT)
            .build()
    }
    single {
        StockAnalystClient(
            httpClient = get(),
            json = get(),
            baseUrl = marketDataConfig.stockAnalystApiUrl,
            metrics = get(),
            requestLimiter = StockAnalystRequestLimiter(marketDataConfig.stockAnalystMaxConcurrentRequests)
        )
    }
    single { BlsCpiClient(httpClient = get(), json = get(), baseUrl = marketDataConfig.blsApiUrl, metrics = get()) }
    single { UsInflationAdjustmentProvider(config = get(), client = get(), cache = get(), clock = get()) }
    single { GoldApiClient(httpClient = get(), json = get(), baseUrl = marketDataConfig.goldApiUrl) }
    single { EdoCalculatorClient(httpClient = get(), json = get(), baseUrl = marketDataConfig.edoCalculatorApiUrl, metrics = get()) }
    single {
        EdoSeriesCatalogService(
            fetchCatalog = { get<EdoCalculatorClient>().seriesCatalog() },
            clock = get(),
            enabled = marketDataConfig.enabled
        )
    }
    single<CurrentInstrumentValuationProvider> {
        RemoteCurrentInstrumentValuationProvider(
            config = get(),
            stockAnalystClient = get(),
            marketDataFailureAuditService = get(),
            snapshotCacheService = get()
        )
    }
    single<HistoricalInstrumentValuationProvider> {
        RemoteHistoricalInstrumentValuationProvider(
            config = get(),
            stockAnalystClient = get(),
            marketDataFailureAuditService = get(),
            snapshotCacheService = get()
        )
    }
    single<EdoLotValuationProvider> {
        RemoteEdoLotValuationProvider(
            config = get(),
            edoCalculatorClient = get(),
            marketDataFailureAuditService = get(),
            snapshotCacheService = get()
        )
    }
    single<ReferenceSeriesProvider> {
        RemoteReferenceSeriesProvider(
            config = get(),
            stockAnalystClient = get(),
            goldApiClient = get(),
            marketDataFailureAuditService = get(),
            snapshotCacheService = get()
        )
    }
    single<FxRateHistoryProvider> {
        RemoteFxRateHistoryProvider(
            config = get(),
            stockAnalystClient = get(),
            snapshotCacheService = get()
        )
    }
    single<InflationAdjustmentProvider> {
        RemoteInflationAdjustmentProvider(
            config = get(),
            edoCalculatorClient = get(),
            snapshotCacheService = get(),
            clock = get()
        )
    }
    single {
        TransactionFxConversionService(
            fxRateHistoryProvider = get()
        )
    }

    if (repositoryBindingMode == RepositoryBindingMode.SQLITE_RUNTIME) {
        single(createdAtStart = true) { PersistenceResources(config) }
        single<DataSource> { get<PersistenceResources>().dataSource }
        single { JdbcConnectionManager(dataSource = get()) }
        single<PersistenceTransactionRunner> { get<JdbcConnectionManager>() }
        single<BackupChangeStateRepository> { JdbcBackupChangeStateRepository(connectionManager = get()) }
        single<AppPreferenceRepository> { JdbcAppPreferenceRepository(connectionManager = get()) }
        single<OperationalStateRepository> { JdbcOperationalStateRepository(connectionManager = get()) }
        single<AuditEventRepository> { JdbcAuditEventRepository(dataSource = get(), json = get()) }
        single<AccountRepository> { JdbcAccountRepository(connectionManager = get()) }
        single<InstrumentRepository> { JdbcInstrumentRepository(connectionManager = get()) }
        single<PortfolioTargetRepository> { JdbcPortfolioTargetRepository(connectionManager = get()) }
        single<ReadModelCacheRepository> { JdbcReadModelCacheRepository(dataSource = get()) }
        single<TransactionRepository> { JdbcTransactionRepository(connectionManager = get()) }
        single<TransactionImportProfileRepository> { JdbcTransactionImportProfileRepository(connectionManager = get(), json = get()) }
        single<WebPushSubscriptionRepository> { JdbcWebPushSubscriptionRepository(connectionManager = get()) }
    } else {
        single<PersistenceTransactionRunner> {
            object : PersistenceTransactionRunner {
                override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
            }
        }
        single<BackupChangeStateRepository> { InMemoryBackupChangeStateRepository() }
        single<AppPreferenceRepository> { InMemoryAppPreferenceRepository() }
        single<OperationalStateRepository> { InMemoryOperationalStateRepository() }
        single<AuditEventRepository> { InMemoryAuditEventRepository() }
        single<AccountRepository> { InMemoryAccountRepository() }
        single<InstrumentRepository> { InMemoryInstrumentRepository() }
        single<PortfolioTargetRepository> { InMemoryPortfolioTargetRepository() }
        single<ReadModelCacheRepository> { InMemoryReadModelCacheRepository() }
        single<TransactionRepository> { InMemoryTransactionRepository() }
        single<TransactionImportProfileRepository> { InMemoryTransactionImportProfileRepository() }
        single<WebPushSubscriptionRepository> { InMemoryWebPushSubscriptionRepository() }
    }

    single { AppPreferenceService(repository = get(), json = get(), clock = get()) }
    single {
        OperationalStateService(
            repository = get(),
            json = get(),
            clock = get(),
            legacyPreferenceRepository = get()
        )
    }
    single { MarketDataSnapshotCacheService(operationalStateService = get(), metrics = get()) }
    single { ReadModelComputationCoordinator() }
    single { ReadModelSnapshotService(repository = get(), json = get(), clock = get(), coordinator = get()) }
    single {
        PortfolioOverviewSnapshotService(
            repository = get(), json = get(), clock = get(), coordinator = get(),
            descriptors = get(), readModel = get(), marketDataEnabled = marketDataConfig.enabled, metrics = get()
        )
    }
    single {
        ReadModelCacheService(
            repository = get(),
            json = get(),
            clock = get(),
            computationCoordinator = get()
        )
    }
    single { AuditLogService(auditEventRepository = get(), clock = get()) }
    single { MarketDataFailureAuditService(auditLogService = get()) }
    single<PortfolioPushNotifier> {
        WebPushNotificationService(
            config = get(),
            subscriptionRepository = get(),
            json = get(),
            clock = get()
        )
    }
    single { AccountService(accountRepository = get(), auditLogService = get(), clock = get()) }
    if (repositoryBindingMode == RepositoryBindingMode.SQLITE_RUNTIME) {
        single<ValuationProbeService> {
            RemoteValuationProbeService(
                marketDataConfig = get(),
                stockAnalystClient = get(),
                clock = get()
            )
        }
    } else {
        single<ValuationProbeService> { object : ValuationProbeService {
            override suspend fun verifyStockAnalystSymbol(symbol: String) = Unit
        } }
    }
    single { InstrumentService(instrumentRepository = get(), auditLogService = get(), valuationProbeService = get(), clock = get()) }
    single {
        TransactionImportProfileService(
            repository = get(),
            accountRepository = get(),
            auditLogService = get(),
            clock = get()
        )
    }
    single {
        val changes = get<BackupChangeStateRepository>()
        TransactionCsvImportService(
            profileRepository = get(),
            accountRepository = get(),
            instrumentRepository = get(),
            transactionService = get(),
            transactionRunner = get(),
            currentRevision = { changes.get().currentRevision }
        )
    }
    single {
        TransactionService(
            transactionRepository = get(),
            accountRepository = get(),
            instrumentRepository = get(),
            transactionRunner = get(),
            auditLogService = get(),
            clock = get()
        )
    }
    single {
        PortfolioTargetService(
            portfolioTargetRepository = get(),
            auditLogService = get(),
            clock = get(),
            readModelCacheService = get()
        )
    }
    single {
        PortfolioBenchmarkSettingsService(
            appPreferenceService = get(),
            auditLogService = get(),
            clock = get(),
            defaultEquityBenchmarkSymbol = marketDataConfig.equityBenchmarkSymbol,
            valuationProbeService = get()
        )
    }
    single {
        PortfolioRebalancingSettingsService(
            appPreferenceService = get(),
            auditLogService = get(),
            clock = get()
        )
    }
    single {
        PortfolioWithdrawalSettingsService(
            appPreferenceService = get(),
            accountRepository = get(),
            auditLogService = get(),
            clock = get()
        )
    }
    single { PortfolioWithdrawalPlanningService() }
    single {
        PortfolioReadModelService(
            accountRepository = get(),
            instrumentRepository = get(),
            transactionRepository = get(),
            currentInstrumentValuationProvider = get(),
            edoLotValuationProvider = get(),
            transactionFxConversionService = get(),
            clock = get(),
            marketDataStaleAfterDays = marketDataConfig.staleAfterDays,
            cacheDescriptorService = get(),
            computationCoordinator = get()
        )
    }
    single {
        PortfolioReadModelCacheDescriptorService(
            accountRepository = get(),
            appPreferenceRepository = get(),
            operationalStateService = get(),
            instrumentRepository = get(),
            portfolioTargetRepository = get(),
            transactionRepository = get(),
            marketDataCacheFingerprint = listOf(
                marketDataConfig.enabled.toString(),
                marketDataConfig.stockAnalystApiUrl,
                marketDataConfig.edoCalculatorApiUrl,
                marketDataConfig.blsApiUrl,
                marketDataConfig.goldApiUrl,
                marketDataConfig.goldApiKey.orEmpty(),
                marketDataConfig.staleAfterDays.toString(),
                marketDataConfig.usdPlnSymbol,
                marketDataConfig.goldBenchmarkSymbol,
                marketDataConfig.equityBenchmarkSymbol,
                marketDataConfig.bondBenchmarkSymbol
            ).joinToString(separator = "|"),
            clock = get()
        )
    }
    single {
        PortfolioAllocationService(
            portfolioTargetRepository = get(),
            portfolioReadModelService = get(),
            rebalancingSettingsService = get()
        )
    }
    single {
        PortfolioWithdrawalService(
            portfolioReadModelService = get(),
            portfolioTargetService = get(),
            portfolioWithdrawalSettingsService = get(),
            portfolioWithdrawalPlanningService = get()
        )
    }
    single {
        PortfolioHistoryService(
            accountRepository = get(),
            instrumentRepository = get(),
            portfolioTargetRepository = get(),
            transactionRepository = get(),
            historicalInstrumentValuationProvider = get(),
            edoLotValuationProvider = get(),
            referenceSeriesProvider = get(),
            inflationAdjustmentProvider = get(),
            transactionFxConversionService = get(),
            benchmarkSettingsService = get(),
            clock = get(),
            marketDataStaleAfterDays = marketDataConfig.staleAfterDays,
            cacheDescriptorService = get(),
            computationCoordinator = get()
        )
    }
    single {
        PortfolioReturnsService(
            transactionRepository = get(),
            portfolioHistoryService = get(),
            transactionFxConversionService = get(),
            referenceSeriesProvider = get(),
            inflationAdjustmentProvider = get(),
            benchmarkSettingsService = get(),
            clock = get(),
            cacheDescriptorService = get(),
            computationCoordinator = get(),
            usdInflationAdjustmentProvider = get<UsInflationAdjustmentProvider>()
        )
    }
    single {
        PortfolioAlertSettingsService(
            config = get(),
            appPreferenceService = get(),
            auditLogService = get(),
            clock = get()
        )
    }
    single {
        PortfolioAlertService(
            alertSettingsService = get(),
            portfolioReadModelService = get(),
            portfolioAllocationService = get(),
            portfolioReturnsService = get(),
            operationalStateService = get(),
            pushNotifier = get(),
            clock = get()
        )
    }
    single {
        PortfolioTransferService(
            accountRepository = get(),
            appPreferenceRepository = get(),
            instrumentRepository = get(),
            portfolioTargetRepository = get(),
            transactionRepository = get(),
            transactionImportProfileRepository = get(),
            transactionRunner = get(),
            auditLogService = get(),
            clock = get(),
            readModelCacheService = get()
        )
    }
    single {
        PortfolioBackupService(
            config = get(),
            transferService = get(),
            transactionRunner = get(),
            changeStateRepository = get(),
            auditLogService = get(),
            json = get(),
            clock = get()
        )
    }
    single {
        ReadModelRefreshService(
            config = get(),
            readModelCacheService = get(),
            descriptorService = get(),
            portfolioHistoryService = get(),
            portfolioReturnsService = get(),
            portfolioAlertService = get(),
            auditLogService = get(),
            clock = get(),
            metrics = get()
        )
    }
    single {
        MarketDataRecheckService(
            config = get(),
            snapshotCacheService = get(),
            instrumentService = get(),
            currentInstrumentValuationProvider = get(),
            historicalInstrumentValuationProvider = get(),
            edoLotValuationProvider = get(),
            referenceSeriesProvider = get(),
            fxRateHistoryProvider = get(),
            inflationAdjustmentProvider = get(),
            clock = get(),
            usdInflationAdjustmentProvider = get<UsInflationAdjustmentProvider>()
        )
    }
    single {
        SystemReadinessService(
            persistenceConfig = get(),
            backupConfig = get(),
            marketDataConfig = get(),
            authConfig = get(),
            clock = get(),
            dataSource = if (repositoryBindingMode == RepositoryBindingMode.SQLITE_RUNTIME) get<DataSource>() else null,
            stockAnalystClient = get(),
            edoCalculatorClient = get(),
            goldApiClient = get()
        )
    }
}
