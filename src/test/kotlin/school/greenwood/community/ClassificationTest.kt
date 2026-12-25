package school.greenwood.community

import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.Application
import io.ktor.server.testing.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*

/** Classification IA 100 % côté serveur : Jev/System One avec la clé du
 *  serveur, seuil de confiance, heuristique de repli, dates et cache. */
class ClassificationTest {

    private class FauxOpenCode(
        val statut: Int = 200,
        val réponse: String = """{"model":"jev-1.14","answers":{"decision":{"type":"choice","choice":"Examen","confidence":0.9,"probabilities":{"Devoir":0.05,"Examen":0.95}}}}""",
    ) {
        val appels = AtomicInteger()
        val dernierCorps = AtomicReference<String>()
        val dernièreAutorisation = AtomicReference<String>()
        private val serveur = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { s ->
            s.createContext("/systemone") { échange ->
                appels.incrementAndGet()
                dernierCorps.set(échange.requestBody.readAllBytes().decodeToString())
                dernièreAutorisation.set(échange.requestHeaders.getFirst("Authorization"))
                val octets = réponse.encodeToByteArray()
                échange.responseHeaders.add("Content-Type", "application/json")
                échange.sendResponseHeaders(statut, octets.size.toLong())
                échange.responseBody.use { it.write(octets) }
            }
            s.start()
        }
        val url: String get() = "http://127.0.0.1:${serveur.address.port}/systemone"
        fun arrêter() = serveur.stop(0)
    }

    private fun avecOpenCode(oc: FauxOpenCode): Application.() -> Unit = {
        module(
            stockageTemporaire(),
            jetonAdmin = null,
            origines = emptyList(),
            jevApiKey = null,
            opencodeApiKey = "oc_sk_test",
            opencodeJevUrl = oc.url,
            opencodeJevModel = "jev-1.14",
        )
    }

    private fun sansCle(): Application.() -> Unit = {
        module(
            stockageTemporaire(),
            jetonAdmin = null,
            origines = emptyList(),
            jevApiKey = null,
            opencodeApiKey = null,
        )
    }

    @Test
    fun `sans cle Jev le serveur classe par heuristique et extrait les dates`() = testApplication {
        application(sansCle())
        val rep = client.post("/ia/classer") {
            contentType(ContentType.Application.Json)
            setBody(
                """
                {
                  "devoirs":[
                    {"id":"d1","titre":"DS n°3","description":"Devoir surveillé","matiere":"Mathématiques"},
                    {"id":"d2","titre":"Exercices p. 42","description":"À rendre lundi","matiere":"Français"}
                  ],
                  "evenements":[
                    {"id":"e1","titre":"Sortie au musée","description":"Départ 8h30","date":"2027-02-05"},
                    {"id":"e2","titre":"Réunion parents","description":"Le 15 janvier 2027","date":null}
                  ]
                }
                """.trimIndent(),
            )
        }
        assertEquals(HttpStatusCode.OK, rep.status)
        val racine = Json.parseToJsonElement(rep.bodyAsText()).jsonObject
        val devoirs = racine["devoirs"]!!.jsonArray
        assertEquals("Examen", devoirs[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("Heuristique", devoirs[0].jsonObject["origine"]!!.jsonPrimitive.content)
        assertEquals("Devoir", devoirs[1].jsonObject["type"]!!.jsonPrimitive.content)
        val evenements = racine["evenements"]!!.jsonArray
        assertEquals("Sortie", evenements[0].jsonObject["categorie"]!!.jsonPrimitive.content)
        assertEquals("2027-02-05", evenements[0].jsonObject["date"]!!.jsonPrimitive.content)
        assertEquals("Réunion", evenements[1].jsonObject["categorie"]!!.jsonPrimitive.content)
        assertEquals("2027-01-15", evenements[1].jsonObject["date"]!!.jsonPrimitive.content)
    }

    @Test
    fun `Jev est appele cote serveur avec sa cle et sa reponse est retenue au-dessus du seuil`() = testApplication {
        val oc = FauxOpenCode()
        try {
            application(avecOpenCode(oc))
            val rep = client.post("/ia/classer") {
                contentType(ContentType.Application.Json)
                setBody("""{"devoirs":[{"id":"d1","titre":"Chapitre 4","description":"Exercices 1 à 5","matiere":"Mathématiques"}]}""")
            }
            assertEquals(HttpStatusCode.OK, rep.status)
            assertEquals("Bearer oc_sk_test", oc.dernièreAutorisation.get())
            val envoyé = Json.parseToJsonElement(oc.dernierCorps.get()).jsonObject
            assertEquals("jev-1.14", envoyé["model"]!!.jsonPrimitive.content)
            assertTrue(envoyé["state"]!!.jsonPrimitive.content.contains("Chapitre 4"))
            val décision = Json.parseToJsonElement(rep.bodyAsText()).jsonObject["devoirs"]!!.jsonArray[0].jsonObject
            assertEquals("Examen", décision["type"]!!.jsonPrimitive.content)
            assertEquals("Jev", décision["origine"]!!.jsonPrimitive.content)
            assertEquals(0.9, décision["confiance"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        } finally {
            oc.arrêter()
        }
    }

    @Test
    fun `sous le seuil de confiance l'heuristique serveur tranche`() = testApplication {
        val oc = FauxOpenCode(
            réponse = """{"model":"jev-1.14","answers":{"decision":{"type":"choice","choice":"Devoir","confidence":0.55,"probabilities":{"Devoir":0.55,"Examen":0.45}}}}""",
        )
        try {
            application(avecOpenCode(oc))
            val rep = client.post("/ia/classer") {
                contentType(ContentType.Application.Json)
                setBody("""{"devoirs":[{"id":"d1","titre":"Contrôle de SVT","description":"Chapitre 2","matiere":"SVT"}]}""")
            }
            assertEquals(HttpStatusCode.OK, rep.status)
            val décision = Json.parseToJsonElement(rep.bodyAsText()).jsonObject["devoirs"]!!.jsonArray[0].jsonObject
            assertEquals("Examen", décision["type"]!!.jsonPrimitive.content)
            assertEquals("Heuristique", décision["origine"]!!.jsonPrimitive.content)
        } finally {
            oc.arrêter()
        }
    }

    @Test
    fun `le cache memoire evite de rappeler Jev pour le meme contenu`() = testApplication {
        val oc = FauxOpenCode()
        try {
            application(avecOpenCode(oc))
            val corps = """{"devoirs":[{"id":"d1","titre":"Chapitre 4","description":"Exercices 1 à 5","matiere":"Mathématiques"}]}"""
            repeat(2) {
                val rep = client.post("/ia/classer") {
                    contentType(ContentType.Application.Json)
                    setBody(corps)
                }
                assertEquals(HttpStatusCode.OK, rep.status)
            }
            assertEquals(1, oc.appels.get())
        } finally {
            oc.arrêter()
        }
    }

    @Test
    fun `un corps invalide ou trop grand est refuse`() = testApplication {
        application(sansCle())
        val invalide = client.post("/ia/classer") {
            contentType(ContentType.Application.Json)
            setBody("""{"devoirs":"pas une liste"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, invalide.status)
        assertTrue(invalide.bodyAsText().contains("corps de classification invalide"), invalide.bodyAsText())

        val sansId = client.post("/ia/classer") {
            contentType(ContentType.Application.Json)
            setBody("""{"devoirs":[{"id":"","titre":"Test"}]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, sansId.status)

        val trop = client.post("/ia/classer") {
            contentType(ContentType.Application.Json)
            val éléments = (1..LIMITE_ELEMENTS_CLASSIFICATION + 1).joinToString(",") {
                """{"id":"d$it","titre":"T$it"}"""
            }
            setBody("""{"devoirs":[$éléments]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, trop.status)

        val énorme = client.post("/ia/classer") {
            contentType(ContentType.Application.Json)
            setBody("""{"devoirs":[{"id":"d1","titre":"${"a".repeat(TAILLE_CLASSIFICATION_MAXIMALE)}"}]}""")
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, énorme.status)
    }

    @Test
    fun `le parseur Jev accepte les variantes de libelles et de probabilites`() {
        val r1 = parseDecisionJev("""{"choice":"Devoir","probabilities":[{"label":"Devoir","probability":0.88}]}""")
        assertEquals(DecisionJev("Devoir", 0.88), r1)
        assertNull(parseDecisionJev("""{"confidence":0.5}"""))
    }
}
