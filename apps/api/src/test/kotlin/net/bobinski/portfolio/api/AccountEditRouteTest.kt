package net.bobinski.portfolio.api

import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AccountEditRouteTest {
    @Test
    fun `account metadata edits preserve identity and accounting terms`() = testApplication {
        application { module() }
        val created = client.post("/v1/accounts") {
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Old","institution":"A","type":"BROKERAGE","baseCurrency":"PLN"}""")
        }
        val before = Json.parseToJsonElement(created.bodyAsText()).jsonObject
        val path = "/v1/accounts/" + before.getValue("id").jsonPrimitive.content
        val updated = client.put(path) {
            contentType(ContentType.Application.Json)
            setBody("""{"name":"New","institution":"B"}""")
        }
        assertEquals(HttpStatusCode.OK, updated.status)
        val after = Json.parseToJsonElement(updated.bodyAsText()).jsonObject
        listOf("id", "type", "baseCurrency", "createdAt", "isActive").forEach { assertEquals(before[it], after[it]) }
        assertEquals("New", after.getValue("name").jsonPrimitive.content)
        assertEquals(HttpStatusCode.BadRequest, client.put(path) {
            contentType(ContentType.Application.Json)
            setBody("""{"name":"","institution":"B"}""")
        }.status)
    }
}
