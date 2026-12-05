package net.bobinski.portfolio.api.marketdata.service

import com.sun.net.httpserver.HttpServer
import io.ktor.server.config.MapApplicationConfig
import java.math.BigDecimal
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.bobinski.portfolio.api.config.AppJsonFactory
import net.bobinski.portfolio.api.domain.service.OperationalStateService
import net.bobinski.portfolio.api.marketdata.client.BlsCpiClient
import net.bobinski.portfolio.api.marketdata.config.MarketDataConfig
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryOperationalStateRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class UsInflationAdjustmentProviderTest {
    @Test
    fun `published levels produce exact cumulative inflation and monthly deflation`() = runBlocking {
        Fixture().use { f ->
            val result = f.provider.cumulativeBetween(JANUARY, MARCH) as InflationAdjustmentResult.Success
            assertEquals(MARCH, result.until)
            assertEquals(1.01, result.multiplier.toDouble())
            assertFalse(result.fromCache)
            val monthly = f.provider.monthlySeries(JANUARY, MARCH) as InflationSeriesResult.Success
            assertEquals(1.02, monthly.points.first().multiplier.toDouble())
            assertTrue(monthly.points.last().multiplier < BigDecimal.ONE)
            assertEquals(1, f.requests.size)
            assertEquals("CPI_INDEX", f.cache.listSnapshots().single().snapshotType)
        }
    }

    @Test
    fun `lagging publication returns only the published month without stale status`() = runBlocking {
        Fixture().use { f ->
            f.levels.remove("2026-02")
            val result = f.provider.cumulativeBetween(JANUARY, MARCH) as InflationAdjustmentResult.Success
            assertEquals(YearMonth.parse("2026-02"), result.until)
            assertFalse(result.fromCache)
            assertEquals(MarketDataSnapshotStatus.FRESH, f.cache.listSnapshots().single().status)
        }
    }

    @Test
    fun `missing interior month permits endpoint ratio but never invented monthly rates`() = runBlocking {
        Fixture().use { f ->
            f.levels.putAll(mapOf("2025-09" to "100", "2025-10" to "-", "2025-11" to "101"))
            val result = f.provider.cumulativeBetween(YearMonth.parse("2025-10"), MARCH) as InflationAdjustmentResult.Success
            assertEquals(1.01, result.multiplier.toDouble())
            assertTrue(f.provider.monthlySeries(YearMonth.parse("2025-10"), MARCH) is InflationSeriesResult.Failure)
            val unavailable = f.provider.cumulativeBetween(YearMonth.parse("2025-11"), MARCH) as InflationAdjustmentResult.Failure
            assertEquals(YearMonth.parse("2025-10"), unavailable.missingMonth)
            f.clock.advance(Duration.ofDays(1))
            f.statusCode = 503
            val cachedGap = f.provider.cumulativeBetween(YearMonth.parse("2025-11"), MARCH) as InflationAdjustmentResult.Failure
            assertEquals(unavailable.missingMonth, cachedGap.missingMonth)
            assertTrue(f.provider.cumulativeBetween(JANUARY, MARCH) is InflationAdjustmentResult.Success)
        }
    }

    @Test
    fun `concurrent periods and a new process reuse the persistent daily cache`() = runBlocking {
        Fixture().use { f ->
            List(8) { async { f.provider.cumulativeBetween(JANUARY, MARCH) } }.awaitAll()
            val restarted = f.newProvider().cumulativeBetween(JANUARY, MARCH) as InflationAdjustmentResult.Success
            assertEquals(1, f.requests.size)
            assertFalse(restarted.fromCache)
        }
    }

    @Test
    fun `outages preserve stale data and retry only after persistent cooldown`() = runBlocking {
        Fixture().use { f ->
            f.provider.cumulativeBetween(JANUARY, MARCH)
            f.clock.advance(Duration.ofDays(1))
            f.statusCode = 503
            val stale = f.provider.cumulativeBetween(JANUARY, MARCH) as InflationAdjustmentResult.Success
            assertTrue(stale.fromCache)
            f.newProvider().cumulativeBetween(JANUARY, MARCH)
            assertEquals(2, f.requests.size)
            assertEquals(MarketDataSnapshotStatus.FAILED, f.cache.listSnapshots().single().status)
            f.clock.advance(Duration.ofHours(6))
            f.statusCode = 200
            f.levels["2026-02"] = "103"
            val recovered = f.provider.cumulativeBetween(JANUARY, MARCH) as InflationAdjustmentResult.Success
            assertEquals(1.03, recovered.multiplier.toDouble())
            assertFalse(recovered.fromCache)
            assertEquals(3, f.requests.size)
        }
    }

    @Test
    fun `BLS quota errors inside HTTP 200 are failures without a fabricated result`() = runBlocking {
        Fixture().use { f ->
            f.bodyOverride = """{"status":"REQUEST_NOT_PROCESSED","message":["Daily threshold exceeded"]}"""
            val unavailable = f.provider.cumulativeBetween(JANUARY, MARCH) as InflationAdjustmentResult.Failure
            assertNull(unavailable.missingMonth)
            assertTrue(f.provider.cumulativeBetween(JANUARY, MARCH) is InflationAdjustmentResult.Failure)
            assertEquals(1, f.requests.size)
        }
    }

    @Test
    fun `long history is split into at most ten year requests including the preceding CPI month`() = runBlocking {
        Fixture().use { f ->
            var month = YearMonth.parse("2010-12")
            while (month < MARCH) {
                f.levels[month.toString()] = "100"
                month = month.plusMonths(1)
            }
            val result = f.provider.cumulativeBetween(YearMonth.parse("2011-01"), MARCH) as InflationAdjustmentResult.Success
            assertEquals(1.0, result.multiplier.toDouble())
            assertEquals(listOf(2010 to 2019, 2020 to 2026), f.requests)
        }
    }

    @Test
    fun `invalid index values fail and annual averages are ignored`() = runBlocking {
        Fixture().use { f ->
            f.levels["2026-01"] = "0"
            assertTrue(f.provider.cumulativeBetween(JANUARY, MARCH) is InflationAdjustmentResult.Failure)
            assertNull(f.cache.getCpiIndex(UsInflationAdjustmentProvider.IDENTITY))
        }
    }

    @Test
    fun `disabled market data makes no BLS requests`() = runBlocking {
        Fixture().use { f ->
            val provider = f.newProvider(enabled = false)
            assertTrue(provider.cumulativeBetween(JANUARY, MARCH) is InflationAdjustmentResult.Failure)
            assertTrue(f.requests.isEmpty())
        }
    }

    private class Fixture : AutoCloseable {
        val clock = MutableClock(Instant.parse("2026-03-15T12:00:00Z"))
        private val json = AppJsonFactory.create()
        val cache = MarketDataSnapshotCacheService(OperationalStateService(InMemoryOperationalStateRepository(), json, clock), clock)
        val levels = sortedMapOf("2025-12" to "100", "2026-01" to "102", "2026-02" to "101")
        val requests = mutableListOf<Pair<Int, Int>>()
        var statusCode = 200
        var bodyOverride: String? = null
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/timeseries/data/") { exchange ->
                check(exchange.requestMethod == "POST")
                val request = json.parseToJsonElement(exchange.requestBody.bufferedReader().readText()).jsonObject
                val start = request.getValue("startyear").jsonPrimitive.content.toInt()
                val end = request.getValue("endyear").jsonPrimitive.content.toInt()
                requests += start to end
                val points = levels.filterKeys { it.take(4).toInt() in start..end }.map { (month, value) ->
                    """{"year":"${month.take(4)}","period":"M${month.takeLast(2)}","value":"$value"}"""
                } + """{"year":"$start","period":"M13","value":"999"}"""
                val response = bodyOverride ?: """{"status":"REQUEST_SUCCEEDED","Results":{"series":[{"seriesID":"CUUR0000SA0","data":[${points.joinToString()}]}]}}"""
                val bytes = response.toByteArray()
                exchange.sendResponseHeaders(statusCode, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }
        val provider = newProvider()
        fun newProvider(enabled: Boolean = true) = UsInflationAdjustmentProvider(
            MarketDataConfig.from(MapApplicationConfig()) { if (it == "PORTFOLIO_MARKET_DATA_ENABLED") enabled.toString() else null },
            BlsCpiClient(HttpClient.newHttpClient(), json, "http://127.0.0.1:${server.address.port}"), cache, clock
        )
        override fun close() = server.stop(0)
    }

    private class MutableClock(private var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = now
        fun advance(duration: Duration) { now = now.plus(duration) }
    }

    private companion object {
        val JANUARY: YearMonth = YearMonth.parse("2026-01")
        val MARCH: YearMonth = YearMonth.parse("2026-03")
    }
}
