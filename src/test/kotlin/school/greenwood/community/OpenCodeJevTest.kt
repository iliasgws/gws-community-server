package school.greenwood.community

import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.Application
import io.ktor.server.testing.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*

/** Relais OpenCode Go (Jev / System One) : traduction de la demande et de la réponse. */
class OpenCodeJevTest {
    private class FauxOpenCode(
        val statut: Int = 200,
        val réponse: String = """{"model":"jev-1.14","answers":{"decision":{"type":"choice","choice":"Examen","confidence":0.9,"probabilities":{"Devoir":0.05,"Examen":0.95}}}}""",
        val type: String = "application/json",
    ) {
        val dernierCorps = AtomicReference<String>()
        val dernièreAutorisation = AtomicReference<String>()
        private val serveur = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { s ->
            s.createContext("/systemone") { échange ->
                dernierCorps.set(échange.requestBody.readAllBytes().decodeToString())
                dernièreAutorisation.set(échange.requestHeaders.getFirst("Authorization"))
                val octets = réponse.encodeToByteArray()
                échange.responseHeaders.add("Content-Type", type)
                échange.sendResponseHeaders(statut, octets.size.toLong())
                échange.responseBody.use { it.write(octets) }
            }
            s.start()
        }
        val url: String get() = "http://127.0.0.1:${serveur.address.port}/systemone"
        fun arrêter() = serveur.stop(0)
    }

    private fun avecOpenCode(oc: FauxOpenCode, clé: String? = "oc_sk_test"): Application.() -> Unit = {
        module(
            stockageTemporaire(),
            jetonAdmin = null,
            origines = emptyList(),
            jevApiKey = null,
            opencodeApiKey = clé,
            opencodeJevUrl = oc.url,
            opencodeJevModel = "jev-1.14",
        )
    }

    @Test
    fun `sans clé OpenCode le relais répond 503`() = testApplication {
        application {
            module(
                stockageTemporaire(),
                origines = emptyList(),
                jevApiKey = null,
                opencodeApiKey = null,
            )
        }
        val rep = client.post("/ia/decisions") {
            contentType(ContentType.Application.Json)
            setBody("""{"state":"DS de maths","question":"Devoir ou examen ?","choices":["Devoir","Examen"]}""")
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, rep.status)
        assertTrue(rep.bodyAsText().contains("OPENCODE_API_KEY non configurée"), rep.bodyAsText())
    }

    @Test
    fun `le relais traduit la demande vers System One et la réponse vers le format app`() = testApplication {
        val oc = FauxOpenCode()
        try {
            application(avecOpenCode(oc))
            val rep = client.post("/ia/decisions") {
                contentType(ContentType.Application.Json)
                setBody("""{"state":"Titre : DS de maths","question":"Devoir ou examen ?","choices":["Devoir","Examen"]}""")
            }
            assertEquals(HttpStatusCode.OK, rep.status)
            assertEquals("Bearer oc_sk_test", oc.dernièreAutorisation.get())
            val envoyé = Json.parseToJsonElement(oc.dernierCorps.get()).jsonObject
            assertEquals("jev-1.14", envoyé["model"].toString().trim('"'))
            assertEquals("Titre : DS de maths", envoyé["state"].toString().trim('"'))
            val question = envoyé["questions"]?.jsonObject?.get("decision")?.jsonObject!!
            assertEquals("choice", question["type"].toString().trim('"'))
            assertEquals("Devoir ou examen ?", question["instructions"].toString().trim('"'))
            assertTrue(question["criteria"].toString().contains("Examen"))
            val corps = rep.bodyAsText()
            assertTrue(corps.contains("\"label\":\"Examen\""), corps)
            assertTrue(corps.contains("\"confidence\":0.9"), corps)
            assertTrue(corps.contains("\"probabilities\""), corps)
        } finally {
            oc.arrêter()
        }
    }

    @Test
    fun `un corps sans choix est refusé en 400`() = testApplication {
        val oc = FauxOpenCode()
        try {
            application(avecOpenCode(oc))
            val rep = client.post("/ia/decisions") {
                contentType(ContentType.Application.Json)
                setBody("""{"state":"test","question":"test"}""")
            }
            assertEquals(HttpStatusCode.BadRequest, rep.status)
            assertTrue(rep.bodyAsText().contains("corps de décision invalide"), rep.bodyAsText())
        } finally {
            oc.arrêter()
        }
    }

    @Test
    fun `une réponse OpenCode sans choix est traduite en 502`() = testApplication {
        val oc = FauxOpenCode(réponse = """{"model":"jev-1.14","answers":{}}""")
        try {
            application(avecOpenCode(oc))
            val rep = client.post("/ia/decisions") {
                contentType(ContentType.Application.Json)
                setBody("""{"state":"test","question":"test","choices":["A","B"]}""")
            }
            assertEquals(HttpStatusCode.BadGateway, rep.status)
        } finally {
            oc.arrêter()
        }
    }
}
