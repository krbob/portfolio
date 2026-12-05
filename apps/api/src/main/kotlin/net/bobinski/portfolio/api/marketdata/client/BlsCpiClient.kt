package net.bobinski.portfolio.api.marketdata.client

import java.math.BigDecimal
import java.net.http.HttpClient
import java.time.Duration
import java.time.YearMonth
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.bobinski.portfolio.api.monitoring.PortfolioMetrics

/** CPI-U, all items, US city average, not seasonally adjusted. */
class BlsCpiClient(
    httpClient: HttpClient,
    private val json: Json,
    private val baseUrl: String,
    metrics: PortfolioMetrics = PortfolioMetrics()
) {
    private val transport = UpstreamHttpTransport(httpClient, metrics)

    suspend fun monthlyLevels(from: YearMonth, untilExclusive: YearMonth): Map<YearMonth, BigDecimal?> {
        require(from < untilExclusive)
        val levels = sortedMapOf<YearMonth, BigDecimal?>()
        var firstYear = from.year
        val lastYear = untilExclusive.minusMonths(1).year
        while (firstYear <= lastYear) {
            val endYear = minOf(firstYear + 9, lastYear)
            val payload = transport.post(
                uri = buildUpstreamUri(baseUrl, "/timeseries/data/"),
                timeout = Duration.ofSeconds(10),
                context = UpstreamRequestContext("bls", "monthly-inflation", SERIES_ID),
                requestBody = """{"seriesid":["$SERIES_ID"],"startyear":"$firstYear","endyear":"$endYear"}""",
                decodeSuccess = { json.decodeFromString<BlsResponse>(it) }
            )
            check(payload.status == "REQUEST_SUCCEEDED") { "BLS CPI request failed: ${payload.message.joinToString()}" }
            val series = payload.results.series.singleOrNull()
            check(series?.seriesID == SERIES_ID) { "BLS returned an unexpected CPI series." }
            for (point in requireNotNull(series).data) {
                if (point.period == "M13") continue // Annual averages are not monthly observations.
                check(point.period.matches(Regex("M(0[1-9]|1[0-2])"))) { "BLS returned an invalid CPI month." }
                val month = YearMonth.of(point.year.toInt(), point.period.drop(1).toInt())
                check(month.year in firstYear..endYear) { "BLS returned CPI outside the requested years." }
                val value = if (point.value == "-") null else point.value.toBigDecimal()
                check(value == null || value.signum() > 0) { "BLS returned invalid CPI." }
                check(!levels.containsKey(month)) { "BLS returned duplicate CPI." }
                levels[month] = value
            }
            firstYear = endYear + 1
        }
        val requested = levels.filterKeys { it >= from && it < untilExclusive }
        check(requested.values.any { it != null }) { "BLS returned no CPI data for the requested period." }
        return requested
    }

    companion object {
        const val SERIES_ID = "CUUR0000SA0"
    }
}

@Serializable
private data class BlsResponse(
    val status: String,
    val message: List<String> = emptyList(),
    @SerialName("Results") val results: BlsResults = BlsResults()
)

@Serializable
private data class BlsResults(val series: List<BlsSeries> = emptyList())

@Serializable
private data class BlsSeries(val seriesID: String, val data: List<BlsPoint>)

@Serializable
private data class BlsPoint(val year: String, val period: String, val value: String)
