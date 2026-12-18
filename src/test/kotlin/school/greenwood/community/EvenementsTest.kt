package school.greenwood.community

import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.testing.*
import kotlin.test.*

/** Liste publique des événements communautaires : création, filtres, tri,
 *  pagination, validation et suppression. */
class EvenementsTest {

    private fun Application.avecStockageTemporaire(jetonAdmin: String? = null) =
        module(stockageTemporaire(), jetonAdmin, origines = emptyList(), jevApiKey = null)

    private fun idsDe(corps: String): List<Long> =
        Regex("\\\"id\\\":(\\d+)").findAll(corps).map { it.groupValues[1].toLong() }.toList()

    private fun jetonDe(corps: String): String =
        Regex("\\\"jeton\\\":\\\"([^\\\"]+)\\\"").find(corps)!!.groupValues[1]

    private suspend fun HttpClient.lire(chemin: String, vararg paramètres: Pair<String, String>) =
        get(chemin) { paramètres.forEach { (nom, valeur) -> url.parameters.append(nom, valeur) } }

    private suspend fun HttpClient.nouveauJeton() = jetonDe(post("/compte").bodyAsText())

    private suspend fun HttpClient.evenement(
        jeton: String,
        titre: String,
        date: String,
        description: String? = null,
        categorie: String? = null,
    ): Long {
        val champs = buildList {
            add(""""titre":"$titre"""")
            add(""""date":"$date"""")
            description?.let { add(""""description":"$it"""") }
            categorie?.let { add(""""categorie":"$it"""") }
        }.joinToString(",")
        val rep = post("/evenements") {
            header("Authorization", "Bearer $jeton")
            contentType(ContentType.Application.Json)
            setBody("{$champs}")
        }
        assertEquals(HttpStatusCode.Created, rep.status, rep.bodyAsText())
        return idsDe(rep.bodyAsText()).single()
    }

    // — Création et forme publique ------------------------------------------

    @Test
    fun `la liste des evenements est vide au depart`() = testApplication {
        application { avecStockageTemporaire() }
        val rep = client.get("/evenements")
        assertEquals(HttpStatusCode.OK, rep.status)
        assertEquals("[]", rep.bodyAsText())
        assertEquals("0", rep.headers[HttpHeaders.XTotalCount])
    }

    @Test
    fun `poster un evenement renvoie l'objet public avec les valeurs par defaut`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        val rep = client.post("/evenements") {
            header("Authorization", "Bearer $jeton")
            contentType(ContentType.Application.Json)
            setBody("""{"titre":"Sortie au musée","date":"2027-02-05"}""")
        }
        assertEquals(HttpStatusCode.Created, rep.status)
        val corps = rep.bodyAsText()
        assertTrue(corps.contains(""""titre":"Sortie au musée""""), corps)
        assertTrue(corps.contains(""""description":""""), corps)
        assertTrue(corps.contains(""""categorie":"Autre""""), corps)
        assertTrue(corps.contains(""""date":"2027-02-05""""), corps)
        assertTrue(Regex("\\\"auteurId\\\":\\\"[0-9a-f]{16}\\\"").containsMatchIn(corps), corps)
        assertTrue(Regex("\\\"creeA\\\":\\d+").containsMatchIn(corps), corps)
        assertFalse(corps.contains(jeton), "le jeton de l'auteur reste secret")
    }

    @Test
    fun `poster un evenement sans jeton est refuse`() = testApplication {
        application { avecStockageTemporaire() }
        val rep = client.post("/evenements") {
            contentType(ContentType.Application.Json)
            setBody("""{"titre":"Sortie","date":"2027-02-05"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, rep.status)
    }

    @Test
    fun `la liste publique ne revele jamais le jeton de l'auteur`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        client.evenement(jeton, "Réunion parents-professeurs", "2027-01-15", "Salle polyvalente", "Réunion")
        val corps = client.get("/evenements").bodyAsText()
        assertFalse(corps.contains(jeton))
        assertTrue(corps.contains(""""auteurId":""""))
    }

    // — Validation ------------------------------------------------------------

    @Test
    fun `un evenement invalide est refuse avec 400`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        suspend fun poster(corps: String) = client.post("/evenements") {
            header("Authorization", "Bearer $jeton")
            contentType(ContentType.Application.Json)
            setBody(corps)
        }

        assertEquals(HttpStatusCode.BadRequest, poster("{\"titre\":\"\",\"date\":\"2027-01-15\"}").status)
        assertEquals(HttpStatusCode.BadRequest, poster("{\"titre\":\"   \",\"date\":\"2027-01-15\"}").status)
        assertEquals(HttpStatusCode.BadRequest,
            poster("{\"titre\":\"${"a".repeat(121)}\",\"date\":\"2027-01-15\"}").status)
        assertEquals(HttpStatusCode.BadRequest,
            poster("{\"titre\":\"x\",\"description\":\"${"a".repeat(1001)}\",\"date\":\"2027-01-15\"}").status)
        assertEquals(HttpStatusCode.BadRequest,
            poster("{\"titre\":\"x\",\"categorie\":\"${"a".repeat(41)}\",\"date\":\"2027-01-15\"}").status)
        assertEquals(HttpStatusCode.BadRequest, poster("{\"titre\":\"x\",\"date\":\"15/01/2027\"}").status)
        assertEquals(HttpStatusCode.BadRequest, poster("{\"titre\":\"x\",\"date\":\"2027-02-30\"}").status)
        assertEquals(HttpStatusCode.BadRequest, poster("{\"date\":\"2027-01-15\"}").status)
        assertEquals(HttpStatusCode.BadRequest, poster("{\"titre\":\"x\"}").status)
        assertEquals(HttpStatusCode.BadRequest, poster("{\"titre\":\"x\",\"date\":\"2027-01-15\"").status)
        assertEquals("0", client.get("/evenements").headers[HttpHeaders.XTotalCount])
    }

    @Test
    fun `les bornes exactes sont acceptees`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        client.evenement(jeton, "a".repeat(120), "2027-01-15", "a".repeat(1000), "c".repeat(40))
        assertEquals("1", client.get("/evenements").headers[HttpHeaders.XTotalCount])
    }

    @Test
    fun `un evenement de plus de 10 Ko est refuse`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        val rep = client.post("/evenements") {
            header("Authorization", "Bearer $jeton")
            contentType(ContentType.Application.Json)
            setBody("{\"titre\":\"x\",\"date\":\"2027-01-15\",\"description\":\"${"a".repeat(11_000)}\"}")
        }
        assertEquals(HttpStatusCode.PayloadTooLarge, rep.status)
    }

    // — Filtres, tri et pagination -------------------------------------------

    @Test
    fun `les evenements sont tries par date croissante puis par identifiant`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        val février = client.evenement(jeton, "Sortie au musée", "2027-02-05")
        val janvier1 = client.evenement(jeton, "Réunion parents-professeurs", "2027-01-15")
        val janvier2 = client.evenement(jeton, "Conseil de classe", "2027-01-15")

        val rep = client.get("/evenements")
        assertEquals(listOf(janvier1, janvier2, février), idsDe(rep.bodyAsText()))
        assertEquals("3", rep.headers[HttpHeaders.XTotalCount])
    }

    @Test
    fun `la categorie se filtre sans tenir compte de la casse ni des accents`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        val réunion = client.evenement(jeton, "Réunion parents-professeurs", "2027-01-15", categorie = "Réunion")
        client.evenement(jeton, "Sortie au musée", "2027-02-05", categorie = "Sortie")

        val majuscules = client.lire("/evenements", "categorie" to "RÉUNION")
        assertEquals(listOf(réunion), idsDe(majuscules.bodyAsText()))
        assertEquals("1", majuscules.headers[HttpHeaders.XTotalCount])
        assertEquals(listOf(réunion),
            idsDe(client.lire("/evenements", "categorie" to "reunion").bodyAsText()))
        assertEquals(listOf(réunion),
            idsDe(client.lire("/evenements", "catégorie" to "Réunion").bodyAsText()),
            "nom de paramètre accentué accepté")
        assertEquals("0", client.lire("/evenements", "categorie" to "Autre")
            .headers[HttpHeaders.XTotalCount])
    }

    @Test
    fun `la date se filtre exactement et refuse un format invalide`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        val réunion = client.evenement(jeton, "Réunion", "2027-01-15")
        client.evenement(jeton, "Sortie", "2027-02-05")

        val rep = client.lire("/evenements", "date" to "2027-01-15")
        assertEquals(listOf(réunion), idsDe(rep.bodyAsText()))
        assertEquals("1", rep.headers[HttpHeaders.XTotalCount])
        assertEquals("0", client.lire("/evenements", "date" to "2027-01-16")
            .headers[HttpHeaders.XTotalCount])
        assertEquals(HttpStatusCode.BadRequest, client.lire("/evenements", "date" to "demain").status)
    }

    @Test
    fun `depuis ne renvoie que les evenements recents`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        client.evenement(jeton, "Ancien", "2027-01-15")
        val limiteDeTemps = System.currentTimeMillis()
        Thread.sleep(10)
        val récent = client.evenement(jeton, "Récent", "2027-02-05")

        val rep = client.lire("/evenements", "depuis" to (limiteDeTemps + 1).toString())
        assertEquals(listOf(récent), idsDe(rep.bodyAsText()))
        assertEquals("1", rep.headers[HttpHeaders.XTotalCount])
        assertEquals("2", client.lire("/evenements", "depuis" to "0").headers[HttpHeaders.XTotalCount])
        assertEquals(HttpStatusCode.BadRequest, client.lire("/evenements", "depuis" to "hier").status)
    }

    @Test
    fun `la pagination des evenements annonce le total avant decoupage`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        val un = client.evenement(jeton, "Un", "2027-01-10")
        val deux = client.evenement(jeton, "Deux", "2027-01-11")
        val trois = client.evenement(jeton, "Trois", "2027-01-12")

        val page1 = client.lire("/evenements", "limite" to "2")
        assertEquals(listOf(un, deux), idsDe(page1.bodyAsText()))
        assertEquals("3", page1.headers[HttpHeaders.XTotalCount])

        val page2 = client.lire("/evenements", "limite" to "2", "offset" to "2")
        assertEquals(listOf(trois), idsDe(page2.bodyAsText()))
        assertEquals("3", page2.headers[HttpHeaders.XTotalCount])

        assertEquals(HttpStatusCode.BadRequest, client.lire("/evenements", "limite" to "0").status)
        assertEquals(HttpStatusCode.BadRequest, client.lire("/evenements", "limite" to "501").status)
        assertEquals(HttpStatusCode.BadRequest, client.lire("/evenements", "limite" to "vingt").status)
        assertEquals(HttpStatusCode.BadRequest, client.lire("/evenements", "offset" to "-1").status)
    }

    @Test
    fun `la page par defaut des evenements est bornee a 50 elements`() {
        val stockage = stockageTemporaire()
        repeat(51) { i ->
            stockage.ajouterÉvénement(
                Événement(stockage.id(), "auteur-jeton", "Événement $i", "", "Autre", "2027-01-15", crééÀ = i.toLong()),
            )
        }
        testApplication {
            application { module(stockage, jevApiKey = null) }
            val premièrePage = client.get("/evenements")
            assertEquals(50, idsDe(premièrePage.bodyAsText()).size)
            assertEquals("51", premièrePage.headers[HttpHeaders.XTotalCount])
            assertEquals(listOf(51L), idsDe(client.lire("/evenements", "offset" to "50").bodyAsText()))
        }
    }

    // — Suppression -----------------------------------------------------------

    @Test
    fun `l'auteur peut supprimer son evenement`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        val id = client.evenement(jeton, "Réunion", "2027-01-15")

        val rep = client.delete("/evenements/$id") { header("Authorization", "Bearer $jeton") }
        assertEquals(HttpStatusCode.NoContent, rep.status)
        assertFalse(client.get("/evenements").bodyAsText().contains("Réunion"))
        assertEquals("0", client.get("/evenements").headers[HttpHeaders.XTotalCount])
    }

    @Test
    fun `un autre jeton ne peut pas supprimer l'evenement d'autrui`() = testApplication {
        application { avecStockageTemporaire() }
        val auteur = client.nouveauJeton()
        val autre = client.nouveauJeton()
        val id = client.evenement(auteur, "Réunion", "2027-01-15")

        assertEquals(HttpStatusCode.Forbidden,
            client.delete("/evenements/$id") { header("Authorization", "Bearer $autre") }.status)
        assertEquals("1", client.get("/evenements").headers[HttpHeaders.XTotalCount])
    }

    @Test
    fun `supprimer un evenement sans jeton est refuse`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        val id = client.evenement(jeton, "Réunion", "2027-01-15")

        assertEquals(HttpStatusCode.Unauthorized, client.delete("/evenements/$id").status)
        assertEquals(HttpStatusCode.Unauthorized,
            client.delete("/evenements/$id") { header("Authorization", "Bearer jeton-inexistant") }.status)
    }

    @Test
    fun `le jeton de moderation supprime n'importe quel evenement`() = testApplication {
        application { avecStockageTemporaire(jetonAdmin = "clé-de-modération") }
        val auteur = client.nouveauJeton()
        val id = client.evenement(auteur, "Réunion", "2027-01-15")

        assertEquals(HttpStatusCode.NoContent,
            client.delete("/evenements/$id") { header("Authorization", "Bearer clé-de-modération") }.status)
        assertEquals("0", client.get("/evenements").headers[HttpHeaders.XTotalCount])
    }

    @Test
    fun `supprimer un evenement inconnu ou mal identifie est refuse`() = testApplication {
        application { avecStockageTemporaire() }
        val jeton = client.nouveauJeton()
        assertEquals(HttpStatusCode.NotFound,
            client.delete("/evenements/999") { header("Authorization", "Bearer $jeton") }.status)
        assertEquals(HttpStatusCode.BadRequest,
            client.delete("/evenements/abc") { header("Authorization", "Bearer $jeton") }.status)
    }

    // — Persistance -----------------------------------------------------------

    @Test
    fun `les evenements survivent a un rechargement`() {
        val s1 = stockageTemporaire()
        val id = s1.id()
        s1.ajouterÉvénement(Événement(id, "auteur-jeton", "Réunion", "Salle 12", "Réunion", "2027-01-15", 0))
        val s2 = rouvrir(s1)
        s2.charger()
        val événement = s2.événement(id)!!
        assertEquals("Réunion", événement.titre)
        assertEquals("Réunion", événement.catégorie)
        assertEquals("2027-01-15", événement.date)
        assertEquals(1, s2.événements("reunion", null, null, 0, 50).éléments.size)
    }
}
