package net.bobinski.portfolio.api

import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PortfolioReadModelRouteTest {

    @Test
    fun `overview aggregates cash and holdings on book basis`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount()
        val instrumentId = createInstrument()
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "2000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$instrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "10",
              "unitPrice": "100.00",
              "grossAmount": "1000.00",
              "feeAmount": "5.00",
              "taxAmount": "0",
              "currency": "PLN"
            }
            """.trimIndent()
        )

        val response = client.get("/v1/portfolio/overview")
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(body.contains("\"valuationState\": \"BOOK_ONLY\""))
        assertTrue(body.contains("\"totalBookValuePln\": \"2000.00\""))
        assertTrue(body.contains("\"investedBookValuePln\": \"1005.00\""))
        assertTrue(body.contains("\"cashBalancePln\": \"995.00\""))
        assertTrue(body.contains("\"netContributionsPln\": \"2000.00\""))
        assertTrue(body.contains("\"activeHoldingCount\": 1"))
    }

    @Test
    fun `holdings use average cost and account grouping`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount()
        val instrumentId = createInstrument()
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "2000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$instrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "10",
              "unitPrice": "100.00",
              "grossAmount": "1000.00",
              "feeAmount": "5.00",
              "taxAmount": "0",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$instrumentId",
              "type": "SELL",
              "tradeDate": "2026-03-05",
              "settlementDate": "2026-03-05",
              "quantity": "4",
              "unitPrice": "110.00",
              "grossAmount": "440.00",
              "feeAmount": "0",
              "taxAmount": "0",
              "currency": "PLN"
            }
            """.trimIndent()
        )

        val response = client.get("/v1/portfolio/holdings")
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(body.contains("\"quantity\": \"6\""))
        assertTrue(body.contains("\"costBasisPln\": \"603.00\""))
        assertTrue(body.contains("\"averageCostPerUnitPln\": \"100.50\""))
        assertTrue(body.contains("\"transactionCount\": 2"))
    }

    @Test
    fun `holdings expose EDO lots for redeem guidance`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount()
        val instrumentId = createBondInstrument()
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "15000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$instrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "70",
              "unitPrice": "100.00",
              "grossAmount": "7000.00",
              "feeAmount": "0",
              "taxAmount": "0",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$instrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-22",
              "settlementDate": "2026-03-22",
              "quantity": "30",
              "unitPrice": "100.00",
              "grossAmount": "3000.00",
              "feeAmount": "0",
              "taxAmount": "0",
              "currency": "PLN"
            }
            """.trimIndent()
        )

        val response = client.get("/v1/portfolio/holdings")
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(body.contains("\"instrumentName\": \"EDO0336\""))
        assertTrue(body.contains("\"edoLots\": ["))
        assertTrue(body.contains("\"purchaseDate\": \"2026-03-02\""))
        assertTrue(body.contains("\"purchaseDate\": \"2026-03-22\""))
        assertTrue(body.contains("\"quantity\": \"70\""))
        assertTrue(body.contains("\"quantity\": \"30\""))
    }

    @Test
    fun `accounts expose per-account cash value and gain`() = testApplication {
        application {
            module()
        }

        val primaryAccountId = createAccount(name = "Primary")
        val reserveAccountId = createAccount(name = "Reserve")
        val instrumentId = createInstrument()
        createTransaction(
            """
            {
              "accountId": "$primaryAccountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "2000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$primaryAccountId",
              "instrumentId": "$instrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "10",
              "unitPrice": "100.00",
              "grossAmount": "1000.00",
              "feeAmount": "5.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$reserveAccountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-03",
              "settlementDate": "2026-03-03",
              "grossAmount": "500.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )

        val response = client.get("/v1/portfolio/accounts")
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(body.contains("\"accountName\": \"Primary\""))
        assertTrue(body.contains("\"cashBalancePln\": \"995.00\""))
        assertTrue(body.contains("\"investedBookValuePln\": \"1005.00\""))
        assertTrue(body.contains("\"totalCurrentValuePln\": \"2000.00\""))
        assertTrue(body.contains("\"netContributionsPln\": \"2000.00\""))
        assertTrue(body.contains("\"accountName\": \"Reserve\""))
        assertTrue(body.contains("\"cashBalancePln\": \"500.00\""))
        assertTrue(body.contains("\"portfolioWeightPct\": \"20.00\""))
        assertTrue(body.indexOf("\"accountName\": \"Primary\"") < body.indexOf("\"accountName\": \"Reserve\""))
    }

    @Test
    fun `overview reports transactions missing fx conversion when lookup fails`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount(baseCurrency = "ZZZ")
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "100.00",
              "currency": "ZZZ"
            }
            """.trimIndent()
        )

        val response = client.get("/v1/portfolio/overview")
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(body.contains("\"missingFxTransactions\": 1"))
    }

    @Test
    fun `allocation returns drift against configured targets`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount()
        val equityInstrumentId = createInstrument()
        val bondInstrumentId = createBondInstrument()
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "10000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$equityInstrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "60",
              "unitPrice": "100.00",
              "grossAmount": "6000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$bondInstrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-03",
              "settlementDate": "2026-03-03",
              "quantity": "20",
              "unitPrice": "100.00",
              "grossAmount": "2000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )

        val saveTargetsResponse = client.post("/v1/portfolio/targets") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "items": [
                    { "assetClass": "EQUITIES", "targetWeight": "0.80" },
                    { "assetClass": "BONDS", "targetWeight": "0.20" },
                    { "assetClass": "CASH", "targetWeight": "0.00" }
                  ]
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, saveTargetsResponse.status)

        val response = client.get("/v1/portfolio/allocation")
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(body.contains("\"configured\": true"))
        assertTrue(body.contains("\"toleranceBandPctPoints\": \"5.00\""))
        assertTrue(body.contains("\"rebalancingMode\": \"CONTRIBUTIONS_ONLY\""))
        assertTrue(body.contains("\"recommendedAction\": \"DEPLOY_EXISTING_CASH\""))
        assertTrue(body.contains("\"targetWeightSumPct\": \"100.00\""))
        assertTrue(body.contains("\"contributionToTargetPln\": \"10000.00\""))
        assertTrue(body.contains("\"suggestedContributionPln\": \"2000.00\""))
        assertTrue(body.contains("\"rebalanceAction\": \"BUY\""))
        assertTrue(body.contains("\"status\": \"UNDERWEIGHT\""))
    }

    @Test
    fun `allocation contribution plan returns projected split for new deposit`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount()
        val equityInstrumentId = createInstrument()
        val bondInstrumentId = createBondInstrument()
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "10000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$equityInstrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "60",
              "unitPrice": "100.00",
              "grossAmount": "6000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$bondInstrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-03",
              "settlementDate": "2026-03-03",
              "quantity": "20",
              "unitPrice": "100.00",
              "grossAmount": "2000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )

        val saveTargetsResponse = client.post("/v1/portfolio/targets") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "items": [
                    { "assetClass": "EQUITIES", "targetWeight": "0.80" },
                    { "assetClass": "BONDS", "targetWeight": "0.20" },
                    { "assetClass": "CASH", "targetWeight": "0.00" }
                  ]
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, saveTargetsResponse.status)

        val response = client.get("/v1/portfolio/allocation/contribution-plan?amountPln=4000.00")
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(body.contains("\"amountPln\": \"4000.00\""))
        assertTrue(body.contains("\"equitiesTargetWeightPct\": \"80.00\""))
        assertTrue(body.contains("\"bondsTargetWeightPct\": \"20.00\""))
        assertTrue(body.contains("\"minimalContributionToTolerancePln\": "))
        assertTrue(body.contains("\"scenarios\": ["))
        assertTrue(body.contains("\"plannedContributionPln\": \"3466.67\""))
        assertTrue(body.contains("\"plannedContributionPln\": \"533.33\""))
        assertTrue(body.contains("\"projectedWeightPct\": \"67.62\""))
        assertTrue(body.contains("\"projectedStatus\": \"UNDERWEIGHT\""))
    }

    @Test
    fun `allocation contribution plan accepts an alternative equities target mix`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount()
        val equityInstrumentId = createInstrument()
        val bondInstrumentId = createBondInstrument()
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "10000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$equityInstrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "75",
              "unitPrice": "100.00",
              "grossAmount": "7500.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$bondInstrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-03",
              "settlementDate": "2026-03-03",
              "quantity": "25",
              "unitPrice": "100.00",
              "grossAmount": "2500.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )

        val saveTargetsResponse = client.post("/v1/portfolio/targets") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "items": [
                    { "assetClass": "EQUITIES", "targetWeight": "0.80" },
                    { "assetClass": "BONDS", "targetWeight": "0.20" },
                    { "assetClass": "CASH", "targetWeight": "0.00" }
                  ]
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, saveTargetsResponse.status)

        val response = client.get("/v1/portfolio/allocation/contribution-plan?amountPln=10000.00&equitiesTargetWeightPct=75.00")
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(body.contains("\"overridden\": true"))
        assertTrue(body.contains("\"equitiesTargetWeightPct\": \"75.00\""))
        assertTrue(body.contains("\"bondsTargetWeightPct\": \"25.00\""))
        assertTrue(body.contains("\"plannedContributionPln\": \"7500.00\""))
        assertTrue(body.contains("\"plannedContributionPln\": \"2500.00\""))
    }

    @Test
    fun `manual contribution checks each amount before rounding or summation`() = testApplication {
        application { module() }
        val fields = listOf("equitiesAmountPln", "bondsAmountPln", "cashAmountPln")
        fields.forEach { field ->
            listOf("-0.001", "-1", "10.999", "1e2", "2.3.4").forEach { invalid ->
                val response = client.post("/v1/portfolio/allocation/manual-contribution-preview") {
                    contentType(ContentType.Application.Json)
                    setBody(fields.joinToString(prefix = "{", postfix = "}") {
                        """"$it":"${if (it == field) invalid else "10.00"}""""
                    })
                }
                assertEquals(HttpStatusCode.BadRequest, response.status)
                assertTrue(response.bodyAsText().contains(field))
            }
        }
    }

    @Test
    fun `allocation manual contribution preview projects portfolio after explicit split`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount()
        val equityInstrumentId = createInstrument()
        val bondInstrumentId = createBondInstrument()
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "10000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$equityInstrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "60",
              "unitPrice": "100.00",
              "grossAmount": "6000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$bondInstrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-03",
              "settlementDate": "2026-03-03",
              "quantity": "20",
              "unitPrice": "100.00",
              "grossAmount": "2000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )

        val saveTargetsResponse = client.post("/v1/portfolio/targets") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "items": [
                    { "assetClass": "EQUITIES", "targetWeight": "0.80" },
                    { "assetClass": "BONDS", "targetWeight": "0.20" },
                    { "assetClass": "CASH", "targetWeight": "0.00" }
                  ]
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, saveTargetsResponse.status)

        val response = client.post("/v1/portfolio/allocation/manual-contribution-preview") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "equitiesAmountPln": "3000.00",
                  "bondsAmountPln": "1000.00",
                  "cashAmountPln": "0.00"
                }
                """.trimIndent()
            )
        }
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(body.contains("\"amountPln\": \"4000.00\""))
        assertTrue(body.contains("\"plannedContributionPln\": \"3000.00\""))
        assertTrue(body.contains("\"plannedContributionPln\": \"1000.00\""))
        assertTrue(body.contains("\"projectedWeightPct\": \"64.29\""))
        assertTrue(body.contains("\"projectedWeightPct\": \"21.43\""))
    }

    @Test
    fun `benchmark settings can be saved and read back`() = testApplication {
        application {
            module()
        }

        val saveResponse = client.post("/v1/portfolio/benchmark-settings") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "enabledKeys": ["VWRA", "CUSTOM_1"],
                  "pinnedKeys": ["CUSTOM_1"],
                  "customBenchmarks": [
                    {
                      "key": "CUSTOM_1",
                      "label": "Europe 600",
                      "symbol": "EXSA.DE"
                    }
                  ]
                }
                """.trimIndent()
            )
        }
        val listResponse = client.get("/v1/portfolio/benchmark-settings")
        val body = listResponse.bodyAsText()

        assertEquals(HttpStatusCode.OK, saveResponse.status)
        assertEquals(HttpStatusCode.OK, listResponse.status)
        assertTrue(body.contains("\"enabledKeys\": ["))
        assertTrue(body.contains("\"CUSTOM_1\""))
        assertTrue(body.contains("\"customBenchmarks\": ["))
        assertTrue(body.contains("\"label\": \"Europe 600\""))
        assertTrue(body.contains("\"symbol\": \"EXSA.DE\""))
    }

    @Test
    fun `rebalancing settings can be saved and read back`() = testApplication {
        application {
            module()
        }

        val saveResponse = client.post("/v1/portfolio/rebalancing-settings") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "toleranceBandPctPoints": "3.50",
                  "mode": "ALLOW_TRIMS"
                }
                """.trimIndent()
            )
        }
        val listResponse = client.get("/v1/portfolio/rebalancing-settings")
        val body = listResponse.bodyAsText()

        assertEquals(HttpStatusCode.OK, saveResponse.status)
        assertEquals(HttpStatusCode.OK, listResponse.status)
        assertTrue(body.contains("\"toleranceBandPctPoints\": \"3.50\""))
        assertTrue(body.contains("\"mode\": \"ALLOW_TRIMS\""))
    }

    @Test
    fun `withdrawal planner uses saved account priority and remains read only`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount()
        val instrumentId = createInstrument()
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "10000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$instrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "60",
              "unitPrice": "100.00",
              "grossAmount": "6000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        val defaultSettings = client.get("/v1/portfolio/withdrawal-settings")
        assertEquals(HttpStatusCode.OK, defaultSettings.status)
        assertTrue(defaultSettings.bodyAsText().contains("\"taxWrapper\": \"STANDARD\""))

        val saveSettings = client.post("/v1/portfolio/withdrawal-settings") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "accountRules": [
                    {
                      "accountId": "$accountId",
                      "enabled": true,
                      "taxWrapper": "STANDARD",
                      "taxBufferRatePct": "20.00"
                    }
                  ]
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, saveSettings.status)

        val planResponse = client.post("/v1/portfolio/allocation/withdrawal-plan") {
            contentType(ContentType.Application.Json)
            setBody("""{ "amountPln": "5000.00" }""")
        }
        val body = planResponse.bodyAsText()

        assertEquals(HttpStatusCode.OK, planResponse.status)
        assertTrue(body.contains("\"requestedWithdrawalPln\": \"5000.00\""), body)
        assertTrue(body.contains("\"plannedWithdrawalPln\": \"5000.00\""), body)
        assertTrue(body.contains("\"cashUsedPln\": \"4000.00\""), body)
        assertTrue(body.contains("\"grossSalesPln\": \"1250.00\""), body)
        assertTrue(body.contains("\"estimatedTaxBufferPln\": \"250.00\""), body)
        assertTrue(body.contains("\"projectedTotalValuePln\": \"4750.00\""), body)
        assertTrue(body.contains("\"feasible\": true"), body)

        val transactions = client.get("/v1/transactions").bodyAsText()
        assertEquals(2, Regex("\\\"type\\\":").findAll(transactions).count())
    }

    @Test
    fun `withdrawal planner uses the target phase active on overview date and ignores a future phase`() = testApplication {
        application {
            module()
        }

        val accountId = createAccount()
        val equityInstrumentId = createInstrument()
        val bondInstrumentId = createBondInstrument()
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "type": "DEPOSIT",
              "tradeDate": "2026-03-01",
              "settlementDate": "2026-03-01",
              "grossAmount": "10000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$equityInstrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "60",
              "unitPrice": "100.00",
              "grossAmount": "6000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )
        createTransaction(
            """
            {
              "accountId": "$accountId",
              "instrumentId": "$bondInstrumentId",
              "type": "BUY",
              "tradeDate": "2026-03-02",
              "settlementDate": "2026-03-02",
              "quantity": "40",
              "unitPrice": "100.00",
              "grossAmount": "4000.00",
              "currency": "PLN"
            }
            """.trimIndent()
        )

        val overviewBody = client.get("/v1/portfolio/overview").bodyAsText()
        val overviewAsOf = LocalDate.parse(
            Regex("\"asOf\":\\s*\"([^\"]+)\"").find(overviewBody)!!.groupValues[1]
        )
        val scheduleResponse = client.post("/v1/portfolio/target-schedule") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "phases": [
                    {
                      "effectiveFrom": "${overviewAsOf.minusDays(1)}",
                      "items": [
                        { "assetClass": "EQUITIES", "targetWeight": "0.80" },
                        { "assetClass": "BONDS", "targetWeight": "0.20" }
                      ]
                    },
                    {
                      "effectiveFrom": "${overviewAsOf.plusDays(1)}",
                      "items": [
                        { "assetClass": "EQUITIES", "targetWeight": "0.40" },
                        { "assetClass": "BONDS", "targetWeight": "0.60" }
                      ]
                    }
                  ]
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, scheduleResponse.status, scheduleResponse.bodyAsText())

        val settingsResponse = client.post("/v1/portfolio/withdrawal-settings") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "accountRules": [
                    {
                      "accountId": "$accountId",
                      "enabled": true,
                      "taxWrapper": "STANDARD",
                      "taxBufferRatePct": "0.00"
                    }
                  ]
                }
                """.trimIndent()
            )
        }
        assertEquals(HttpStatusCode.OK, settingsResponse.status, settingsResponse.bodyAsText())

        val planResponse = client.post("/v1/portfolio/allocation/withdrawal-plan") {
            contentType(ContentType.Application.Json)
            setBody("""{ "amountPln": "1000.00" }""")
        }
        val body = planResponse.bodyAsText()

        assertEquals(HttpStatusCode.OK, planResponse.status, body)
        assertTrue(body.contains("\"asOf\": \"$overviewAsOf\""), body)
        assertTrue(
            Regex("\"assetClass\":\\s*\"BONDS\",\\s*\"amountPln\":\\s*\"1000.00\"").containsMatchIn(body),
            body
        )
        assertTrue(
            Regex("\"assetClass\":\\s*\"EQUITIES\",\\s*\"amountPln\":\\s*\"0.00\"").containsMatchIn(body),
            body
        )
        assertTrue(
            Regex("\"assetClass\":\\s*\"EQUITIES\"[\\s\\S]*?\"targetWeightPct\":\\s*\"80.00\"")
                .containsMatchIn(body),
            body
        )
        assertTrue(
            Regex("\"assetClass\":\\s*\"BONDS\"[\\s\\S]*?\"targetWeightPct\":\\s*\"20.00\"")
                .containsMatchIn(body),
            body
        )
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.createAccount(
        name: String = "Primary",
        baseCurrency: String = "PLN"
    ): String {
        val response = client.post("/v1/accounts") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "name": "$name",
                  "institution": "Broker",
                  "type": "BROKERAGE",
                  "baseCurrency": "$baseCurrency"
                }
                """.trimIndent()
            )
        }
        return Regex("\"id\":\\s*\"([^\"]+)\"").find(response.bodyAsText())!!.groupValues[1]
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.createInstrument(): String {
        val response = client.post("/v1/instruments") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "name": "VWCE",
                  "kind": "ETF",
                  "assetClass": "EQUITIES",
                  "symbol": "VWCE.DE",
                  "currency": "EUR",
                  "valuationSource": "STOCK_ANALYST"
                }
                """.trimIndent()
            )
        }
        return Regex("\"id\":\\s*\"([^\"]+)\"").find(response.bodyAsText())!!.groupValues[1]
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.createBondInstrument(): String {
        val response = client.post("/v1/instruments") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "name": "EDO0336",
                  "kind": "BOND_EDO",
                  "assetClass": "BONDS",
                  "currency": "PLN",
                  "valuationSource": "EDO_CALCULATOR",
                  "edoTerms": {
                    "seriesMonth": "2026-03",
                    "firstPeriodRateBps": 500,
                    "marginBps": 150
                  }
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
