package school.greenwood.community

import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.testing.*
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*

/** Relais POST /ia/decisions : clé JEV côté serveur, corps borné, réponse
 *  upstream relayée telle quelle et erreurs traduites sans fuite. */
class JevTest {

    /** Faux service JEV sur la boucle locale ; retient la dernière requête. */
    private class FauxJev(
        val statut: Int = 200,
        val réponse: String = """{"decision":"ok"}""",
        val type: String = "application/json",
    ) {
        val dernierCorps = AtomicReference<String>()
        val dernièreAutorisation = AtomicReference<String>()
        val dernierType = AtomicReference<String>()
        private val serveur = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { s ->
            s.createContext("/api/v1/decisions/run") { échange ->
                dernierCorps.set(échange.requestBody.readAllBytes().decodeToString())
                dernièreAutorisation.set(échange.requestHeaders.getFirst("Authorization"))
                dernierType.set(échange.requestHeaders.getFirst("Content-Type"))
                val octets = réponse.encodeToByteArray()
                échange.responseHeaders.add("Content-Type", type)
                échange.sendResponseHeaders(statut, octets.size.toLong())
                échange.responseBody.use { it.write(octets) }
            }
            s.start()
        }
        val url: String get() = "http://127.0.0.1:${serveur.address.port}/api/v1/decisions/run"
        fun arrêter() = serveur.stop(0)
    }

    private fun avecJev(jev: FauxJev, clé: String? = "cle-secrete"): Application.() -> Unit = {
        module(stockageTemporaire(), jetonAdmin = null, origines = emptyList(), jevApiKey = clé, jevUrl = jev.url)
    }

    @Test
    fun `sans JEV_API_KEY le relais repond 503 en JSON`() = testApplication {
        application { module(stockageTemporaire(), origines = emptyList(), jevApiKey = null) }
        for (clé in listOf(null, "", "   ")) {
            val rep = client.post("/ia/decisions") {
                contentType(ContentType.Application.Json)
                setBody("""{"question":"test"}""")
            }
            assertEquals(HttpStatusCode.ServiceUnavailable, rep.status, "clé=$clé")
            assertTrue(rep.bodyAsText().contains(""""erreur":"OPENCODE_API_KEY non configurée""""), rep.bodyAsText())
        }
    }

    @Test
    fun `le relais transmet le corps et la cle puis renvoie la reponse telle quelle`() = testApplication {
        val jev = FauxJev(statut = 200, réponse = """{"decision":"acceptee","score":0.75}""")
        try {
            application(avecJev(jev))
            val corps = """{"eleve":"anonyme","situation":"retard"}"""
            val rep = client.post("/ia/decisions") {
                contentType(ContentType.Application.Json)
                setBody(corps)
            }
            assertEquals(HttpStatusCode.OK, rep.status)
            assertEquals("""{"decision":"acceptee","score":0.75}""", rep.bodyAsText())
            assertEquals("Bearer cle-secrete", jev.dernièreAutorisation.get())
            assertEquals("application/json", jev.dernierType.get())
            assertEquals(corps, jev.dernierCorps.get(), "le corps est relayé brut, sans transformation")
            assertFalse(rep.bodyAsText().contains("cle-secrete"), "la clé ne sort jamais du serveur")
        } finally {
            jev.arrêter()
        }
    }

    @Test
    fun `un statut 2xx non JSON est traduit en 502`() = testApplication {
        val jev = FauxJev(statut = 200, réponse = "pas du json", type = "text/plain")
        try {
            application(avecJev(jev))
            val rep = client.post("/ia/decisions") {
                contentType(ContentType.Application.Json)
                setBody("""{"question":"test"}""")
            }
            assertEquals(HttpStatusCode.BadGateway, rep.status)
            assertTrue(rep.bodyAsText().contains(""""erreur":""""), rep.bodyAsText())
        } finally {
            jev.arrêter()
        }
    }

    @Test
    fun `une erreur upstream est traduite en 502 avec le statut`() = testApplication {
        val jev = FauxJev(statut = 401, réponse = """{"error":"unauthorized"}""")
        try {
            application(avecJev(jev))
            val rep = client.post("/ia/decisions") {
                contentType(ContentType.Application.Json)
                setBody("""{"question":"test"}""")
            }
            assertEquals(HttpStatusCode.BadGateway, rep.status)
            val corps = rep.bodyAsText()
            assertTrue(corps.contains(""""erreur":"service JEV a répondu 401""""), corps)
            assertFalse(corps.contains("cle-secrete"))
        } finally {
            jev.arrêter()
        }
    }

    @Test
    fun `un service JEV injoignable est traduit en 502`() = testApplication {
        // Port fermé : la connexion est refusée immédiatement.
        application {
            module(stockageTemporaire(), origines = emptyList(),
                jevApiKey = "cle-secrete", jevUrl = "http://127.0.0.1:1/api/v1/decisions/run")
        }
        val rep = client.post("/ia/decisions") {
            contentType(ContentType.Application.Json)
            setBody("""{"question":"test"}""")
        }
        assertEquals(HttpStatusCode.BadGateway, rep.status)
        assertTrue(rep.bodyAsText().contains("service JEV injoignable"), rep.bodyAsText())
    }

    @Test
    fun `un corps de plus de 10 Ko est refuse avant tout appel upstream`() = testApplication {
        val jev = FauxJev()
        try {
            application(avecJev(jev))
            val rep = client.post("/ia/decisions") {
                contentType(ContentType.Application.Json)
                setBody("""{"question":"${"a".repeat(11_000)}"}""")
            }
            assertEquals(HttpStatusCode.PayloadTooLarge, rep.status)
            assertNull(jev.dernierCorps.get(), "aucun appel upstream pour un corps rejeté")
        } finally {
            jev.arrêter()
        }
    }
}
