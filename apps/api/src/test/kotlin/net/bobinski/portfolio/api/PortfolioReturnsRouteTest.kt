package net.bobinski.portfolio.api

import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

class PortfolioReturnsRouteTest {

    @Test
    fun `analytics scopes validate input and keep cached previews separate`() = testApplication {
        application { module() }
        val accountId = createAccount()
        createTransaction("""{"accountId":"$accountId","type":"DEPOSIT","tradeDate":"2026-03-01","grossAmount":"1000","currency":"PLN"}""")
        for (endpoint in listOf("history/daily", "returns")) {
            val itemsKey = if (endpoint == "returns") "periods" else "points"
            for (scope in listOf("ALL", "BONDS", "EQUITIES", "ALL", "BONDS")) {
                val response = client.get("/v1/portfolio/$endpoint?scope=$scope&preferCached=true")
                assertEquals(HttpStatusCode.OK, response.status)
                val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
                assertEquals(scope, (body["scope"]?.jsonPrimitive?.content ?: "ALL"))
                assertEquals(scope != "ALL", body.getValue(itemsKey).jsonArray.isEmpty())
            }
            assertEquals(HttpStatusCode.BadRequest, client.get("/v1/portfolio/$endpoint?scope=CASH").status)
            assertEquals(HttpStatusCode.BadRequest, client.get("/v1/portfolio/$endpoint?scope=").status)
            val implicitAll = client.get("/v1/portfolio/$endpoint?preferCached=true")
            assertTrue(Json.parseToJsonElement(implicitAll.bodyAsText()).jsonObject.getValue(itemsKey).jsonArray.isNotEmpty())
        }
    }

    @Test
    fun `returns endpoint exposes period summary`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount()
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "1000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )

        val response = client.get("/v1/portfolio/returns")
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(body.contains("\"asOf\":"))
        assertTrue(body.contains("\"key\": \"MAX\""))
        assertTrue(body.contains("\"label\": \"MAX\""))
        assertTrue(body.contains("\"timeWeightedReturn\":"))
        assertTrue(body.contains("\"breakdown\":"))
        assertTrue(body.contains("\"benchmarks\":"))
        assertTrue(body.contains("\"rollingReturns\":"))
        assertTrue(body.contains("\"drawdowns\":"))
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.createAccount(): String {
        val response = client.post("/v1/accounts") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "name": "Primary",
                  "institution": "Broker",
                  "type": "BROKERAGE",
                  "baseCurrency": "PLN"
                }
                """.trimIndent()
            )
        }
        return Regex("\"id\":\\s*\"([^\"]+)\"").find(response.bodyAsText())!!.groupValues[1]
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.createTransaction(body: String) {
        val response = client.post("/v1/transactions") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.Created, response.status)
    }
}
