package net.bobinski.portfolio.api.marketdata.config

import io.ktor.server.config.ApplicationConfig
import net.bobinski.portfolio.api.config.readSetting

data class MarketDataConfig(
    val enabled: Boolean,
    val stockAnalystApiUrl: String,
    val stockAnalystUiUrl: String? = null,
    val edoCalculatorApiUrl: String,
    val goldApiUrl: String,
    val goldApiKey: String?,
    val staleAfterDays: Long = 3,
    val usdPlnSymbol: String,
    val goldBenchmarkSymbol: String,
    val equityBenchmarkSymbol: String,
    val bondBenchmarkSymbol: String,
    val stockAnalystMaxConcurrentRequests: Int = 2,
    val blsApiUrl: String = "https://api.bls.gov/publicAPI/v1"
) {
    init {
        require(stockAnalystMaxConcurrentRequests > 0) {
            "PORTFOLIO_STOCK_ANALYST_MAX_CONCURRENT_REQUESTS must be a positive integer"
        }
    }

    companion object {
        fun from(config: ApplicationConfig, env: (String) -> String? = System::getenv): MarketDataConfig = MarketDataConfig(
            enabled = readSetting("PORTFOLIO_MARKET_DATA_ENABLED", config, "portfolio.marketData.enabled", env)
                ?.let(::toBooleanStrictOrNullSafe)
                ?: true,
            stockAnalystApiUrl = readSetting(
                "PORTFOLIO_STOCK_ANALYST_API_URL",
                config,
                "portfolio.marketData.stockAnalystApiUrl",
                env
            ) ?: "http://127.0.0.1:18080",
            stockAnalystUiUrl = readSetting(
                "PORTFOLIO_STOCK_ANALYST_UI_URL",
                config,
                "portfolio.marketData.stockAnalystUiUrl",
                env
            )?.takeIf { it.isNotBlank() },
            stockAnalystMaxConcurrentRequests = readSetting(
                "PORTFOLIO_STOCK_ANALYST_MAX_CONCURRENT_REQUESTS",
                config,
                "portfolio.marketData.stockAnalystMaxConcurrentRequests",
                env
            )?.let { value ->
                requireNotNull(value.toIntOrNull()) {
                    "PORTFOLIO_STOCK_ANALYST_MAX_CONCURRENT_REQUESTS must be a positive integer"
                }
            } ?: 2,
            edoCalculatorApiUrl = readSetting(
                "PORTFOLIO_EDO_CALCULATOR_API_URL",
                config,
                "portfolio.marketData.edoCalculatorApiUrl",
                env
            ) ?: "http://127.0.0.1:18081",
            blsApiUrl = readSetting(
                "PORTFOLIO_BLS_API_URL", config, "portfolio.marketData.blsApiUrl", env
            ) ?: "https://api.bls.gov/publicAPI/v1",
            goldApiUrl = readSetting(
                "PORTFOLIO_GOLD_API_URL",
                config,
                "portfolio.marketData.goldApiUrl",
                env
            ) ?: "https://api.gold-api.com",
            goldApiKey = readSetting(
                "PORTFOLIO_GOLD_API_KEY",
                config,
                "portfolio.marketData.goldApiKey",
                env
            ),
            staleAfterDays = readSetting(
                "PORTFOLIO_MARKET_DATA_STALE_AFTER_DAYS",
                config,
                "portfolio.marketData.staleAfterDays",
                env
            )?.toLongOrNull()?.takeIf { it > 0 } ?: 3,
            usdPlnSymbol = readSetting(
                "PORTFOLIO_USDPLN_SYMBOL",
                config,
                "portfolio.marketData.usdPlnSymbol",
                env
            ) ?: "PLN=X",
            goldBenchmarkSymbol = readSetting(
                "PORTFOLIO_GOLD_BENCHMARK_SYMBOL",
                config,
                "portfolio.marketData.goldBenchmarkSymbol",
                env
            ) ?: "GC=F",
            equityBenchmarkSymbol = readSetting(
                "PORTFOLIO_EQUITY_BENCHMARK_SYMBOL",
                config,
                "portfolio.marketData.equityBenchmarkSymbol",
                env
            ) ?: "VWRA.L",
            bondBenchmarkSymbol = readSetting(
                "PORTFOLIO_BOND_BENCHMARK_SYMBOL",
                config,
                "portfolio.marketData.bondBenchmarkSymbol",
                env
            ) ?: "ETFBTBSP.WA"
        )

        private fun toBooleanStrictOrNullSafe(value: String): Boolean = when (value.trim().lowercase()) {
            "true" -> true
            "false" -> false
            else -> throw IllegalArgumentException("Unsupported boolean value: $value")
        }
    }
}
