package school.greenwood.community

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.text.Normalizer
import java.time.Duration
import java.time.LocalDate

internal val jsonClassification = Json { ignoreUnknownKeys = true }

/*
 * Classification IA côté serveur.
 *
 * L'app n'envoie que des contenus bruts (titre, description, matière/date) et
 * reçoit des décisions finales. Tout le reste vit ici : appel Jev/System One
 * avec la clé du serveur, seuil de confiance, heuristique de repli, extraction
 * des dates et cache mémoire borné. Aucune clé ni logique de classification
 * n'est embarquée dans l'APK.
 */

const val SEUIL_CONFIANCE_JEV = 0.75
const val TAILLE_CLASSIFICATION_MAXIMALE = 256 * 1024
const val LIMITE_ELEMENTS_CLASSIFICATION = 300
private const val DÉLAI_APPEL_JEV_MS = 15_000L

@Serializable
data class DevoirAClasser(
    val id: String,
    val titre: String,
    val description: String? = null,
    val matiere: String = "",
)

@Serializable
data class EvenementAClasser(
    val id: String,
    val titre: String,
    val description: String? = null,
    val date: String? = null,
)

@Serializable
data class DemandeClassification(
    val devoirs: List<DevoirAClasser> = emptyList(),
    val evenements: List<EvenementAClasser> = emptyList(),
)

@Serializable
data class DecisionDevoir(
    val id: String,
    val type: String,
    val confiance: Double,
    val origine: String,
)

@Serializable
data class DecisionEvenement(
    val id: String,
    val categorie: String,
    val confiance: Double,
    val date: String? = null,
    val origine: String,
)

@Serializable
data class ResultatClassification(
    val devoirs: List<DecisionDevoir> = emptyList(),
    val evenements: List<DecisionEvenement> = emptyList(),
)

data class DecisionJev(val label: String, val confiance: Double)

/** Client Jev/System One du serveur : OpenCode Go prioritaire, ancien relais
 *  iajev.com accepté en repli. Toute erreur renvoie null (l'heuristique prend
 *  la suite) sans jamais exposer la clé ni journaliser le contenu. */
internal class DecideurJev(
    private val opencodeApiKey: String?,
    private val opencodeJevUrl: String,
    private val opencodeJevModel: String,
    private val jevApiKey: String?,
    private val jevUrl: String,
    private val client: HttpClient,
) {
    val disponible: Boolean get() = !opencodeApiKey.isNullOrBlank() || !jevApiKey.isNullOrBlank()

    suspend fun decision(etat: String, question: String, choix: List<String>): DecisionJev? {
        if (!disponible) return null
        val depuisOpenCode = !opencodeApiKey.isNullOrBlank()
        val url: String
        val cle: String
        val corpsAppel: String
        if (depuisOpenCode) {
            url = opencodeJevUrl
            cle = opencodeApiKey.orEmpty()
            corpsAppel = corpsOpenCodeJev(etat, question, choix, opencodeJevModel) ?: return null
        } else {
            url = jevUrl
            cle = jevApiKey.orEmpty()
            corpsAppel = buildJsonObject {
                put("state", etat)
                put("question", question)
                put("choices", buildJsonArray { choix.forEach { add(JsonPrimitive(it)) } })
            }.toString()
        }
        val réponse = try {
            val requête = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(DÉLAI_APPEL_JEV_MS))
                .header("Authorization", "Bearer $cle")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "gws-community-server/0.1.0")
                .POST(HttpRequest.BodyPublishers.ofString(corpsAppel))
                .build()
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                client.send(requête, HttpResponse.BodyHandlers.ofString())
            }
        } catch (_: Exception) {
            return null
        }
        if (réponse.statusCode() !in 200..299) return null
        val texte = if (depuisOpenCode) réponseOpenCodeJev(réponse.body().orEmpty()) ?: return null else réponse.body().orEmpty()
        return parseDecisionJev(texte)
    }

    private fun corpsOpenCodeJev(etat: String, question: String, choix: List<String>, modèle: String): String? {
        if (choix.size < 2) return null
        val critères = buildJsonObject { choix.forEach { put(it, JsonPrimitive(it)) } }
        return buildJsonObject {
            put("model", JsonPrimitive(modèle))
            put("state", JsonPrimitive(etat))
            put("questions", buildJsonObject {
                put("decision", buildJsonObject {
                    put("type", JsonPrimitive("choice"))
                    put("instructions", JsonPrimitive(question))
                    put("criteria", critères)
                })
            })
        }.toString()
    }
}

/** Parseur tolérant d'une réponse Jev (label/choice/… + confidence/score ou
 *  probabilité du libellé choisi). */
internal fun parseDecisionJev(texte: String): DecisionJev? {
    val obj = runCatching { Json.parseToJsonElement(texte).jsonObject }.getOrNull() ?: return null
    val label = listOf("label", "choice", "chosen", "decision", "chosenLabel", "selected")
        .firstNotNullOfOrNull { clé ->
            obj[clé]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }
        ?: return null
    val confianceDirecte = obj["confidence"]?.jsonPrimitive?.doubleOrNull
        ?: obj["score"]?.jsonPrimitive?.doubleOrNull
        ?: 0.0
    val probabilité = (obj["probabilities"] as? JsonObject)?.get(label)?.jsonPrimitive?.doubleOrNull
        ?: (obj["probabilities"] as? JsonArray)?.firstNotNullOfOrNull { élément ->
            val o = élément as? JsonObject ?: return@firstNotNullOfOrNull null
            val nom = o["label"]?.jsonPrimitive?.contentOrNull ?: return@firstNotNullOfOrNull null
            if (!nom.equals(label, ignoreCase = true)) return@firstNotNullOfOrNull null
            o["probability"]?.jsonPrimitive?.doubleOrNull
                ?: o["probabilite"]?.jsonPrimitive?.doubleOrNull
                ?: o["score"]?.jsonPrimitive?.doubleOrNull
        }
    val confiance = if (confianceDirecte > 0.0) confianceDirecte else probabilité ?: 0.0
    return DecisionJev(label, confiance)
}

internal object HeuristiquesClassification {

    private val motsExamen = listOf(
        "examen", "examen blanc", "controle", "contrôle", "devoir surveille", "devoir surveillé",
        "ds ", " ds", "interro", "interrogation", "évaluation", "evaluation", "test ",
        "oral", "composition", "partiel", "bac blanc", "qcm", "epreuve", "épreuve",
    )

    fun typeDevoir(titre: String, description: String?, matière: String): DecisionDevoir =
        if (motsExamen.any { normaliser("$titre ${description.orEmpty()} $matière").contains(it) }) {
            DecisionDevoir("", "Examen", 0.6, "Heuristique")
        } else {
            DecisionDevoir("", "Devoir", 0.6, "Heuristique")
        }

    private val catégories = listOf(
        "Réunion" to listOf("reunion", "rencontre", "conseil de classe", "parent"),
        "Sortie" to listOf("sortie", "voyage", "musee", "piscine", "randonnee"),
        "Vacances" to listOf("vacance", "rentree", "fermeture", "conge", "toussaint", "noel"),
        "Examens" to listOf("examen", "controle", "bac ", "compo", "epreuve", "ds "),
        "Sport" to listOf("sport", "tournoi", "match", "cross", "athletisme", "foot", "basket"),
        "Culture" to listOf("spectacle", "theatre", "concert", "festival", "exposition"),
        "Administration" to listOf("inscription", "dossier", "reinscription", "paiement", "administratif", "bourse"),
    )

    fun catégorie(titre: String, description: String?): String {
        val texte = normaliser("$titre ${description.orEmpty()}")
        return catégories.firstOrNull { (_, mots) -> mots.any { texte.contains(it) } }?.first ?: "Autre"
    }

    fun normaliser(texte: String): String =
        Normalizer.normalize(texte.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")

    private val moisFrançais = mapOf(
        "janvier" to 1, "fevrier" to 2, "février" to 2, "mars" to 3, "avril" to 4, "mai" to 5,
        "juin" to 6, "juillet" to 7, "aout" to 8, "août" to 8, "septembre" to 9,
        "octobre" to 10, "novembre" to 11, "decembre" to 12, "décembre" to 12,
    )
    private val slashDate = Regex("""(\d{1,2})/(\d{1,2})/(\d{4})""")
    private val isoDate = Regex("""(\d{4})-(\d{2})-(\d{2})""")
    private val dateTexte = Regex("""(?i)\b(\d{1,2})(?:er)?\s+([a-zéû]+)\s+(\d{4})\b""")

    fun extraireDate(texte: String?): LocalDate? {
        if (texte.isNullOrBlank()) return null
        slashDate.find(texte)?.let { m ->
            val (d, mth, y) = m.destructured
            runCatching { LocalDate.of(y.toInt(), mth.toInt(), d.toInt()) }.getOrNull()?.let { return it }
        }
        isoDate.find(texte)?.let { m ->
            val (y, mth, d) = m.destructured
            runCatching { LocalDate.of(y.toInt(), mth.toInt(), d.toInt()) }.getOrNull()?.let { return it }
        }
        dateTexte.find(texte)?.let { m ->
            val jour = m.groupValues[1].toIntOrNull() ?: return@let
            val mois = moisFrançais[m.groupValues[2].lowercase()] ?: return@let
            val an = m.groupValues[3].toIntOrNull() ?: return@let
            runCatching { LocalDate.of(an, mois, jour) }.getOrNull()?.let { return it }
        }
        return null
    }
}

internal sealed interface DécisionCachee {
    data class Devoir(val type: String, val confiance: Double, val origine: String) : DécisionCachee
    data class Événement(val catégorie: String, val confiance: Double, val date: String?, val origine: String) : DécisionCachee
}

/** Cache mémoire borné (deux mille entrées) : un rafraîchissement ou un second
 *  appareil avec les mêmes contenus ne rappelle pas Jev. */
internal class CacheDécisions(private val capacité: Int = 2_000) {
    private val map = object : LinkedHashMap<String, DécisionCachee>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DécisionCachee>?): Boolean =
            size > capacité
    }

    @Synchronized
    fun obtenir(clé: String): DécisionCachee? = map[clé]

    @Synchronized
    fun enregistrer(clé: String, décision: DécisionCachee) {
        map[clé] = décision
    }
}

/** Classifieur serveur : Jev (seuil 0,75) puis heuristique déterministe.
 *  Les appels Jev sont bornés à six en parallèle par requête. */
internal class ClassifieurServeur(
    private val jev: DecideurJev,
    private val cache: CacheDécisions = CacheDécisions(),
    private val parallélisme: Semaphore = Semaphore(6),
) {

    suspend fun classer(demande: DemandeClassification): ResultatClassification = coroutineScope {
        val devoirs = demande.devoirs.map { devoir -> async { classerDevoir(devoir) } }.awaitAll()
        val evenements = demande.evenements.map { evenement -> async { classerEvenement(evenement) } }.awaitAll()
        ResultatClassification(devoirs, evenements)
    }

    private suspend fun classerDevoir(devoir: DevoirAClasser): DecisionDevoir {
        val clé = "devoir|${HeuristiquesClassification.normaliser(devoir.titre)}|" +
            "${HeuristiquesClassification.normaliser(devoir.description.orEmpty())}|" +
            HeuristiquesClassification.normaliser(devoir.matiere)
        (cache.obtenir(clé) as? DécisionCachee.Devoir)?.let {
            return DecisionDevoir(devoir.id, it.type, it.confiance, it.origine)
        }
        val décision = déciderDevoir(devoir)
        cache.enregistrer(clé, DécisionCachee.Devoir(décision.type, décision.confiance, décision.origine))
        return décision.copy(id = devoir.id)
    }

    private suspend fun déciderDevoir(devoir: DevoirAClasser): DecisionDevoir {
        val choix = listOf("Devoir", "Examen")
        val état = "Titre : ${devoir.titre}\nMatière : ${devoir.matiere}\n" +
            "Description : ${devoir.description.orEmpty().take(800)}"
        val réponse = if (jev.disponible) {
            parallélisme.withPermit {
                jev.decision(état, "Ce travail scolaire est-il un devoir ordinaire ou un examen ?", choix)
            }
        } else {
            null
        }
        if (réponse != null) {
            val type = choix.firstOrNull { it.equals(réponse.label, ignoreCase = true) }
            if (type != null && réponse.confiance >= SEUIL_CONFIANCE_JEV) {
                return DecisionDevoir(devoir.id, type, réponse.confiance, "Jev")
            }
        }
        return HeuristiquesClassification.typeDevoir(devoir.titre, devoir.description, devoir.matiere)
    }

    private suspend fun classerEvenement(événement: EvenementAClasser): DecisionEvenement {
        val date = HeuristiquesClassification.extraireDate(événement.date)
            ?: HeuristiquesClassification.extraireDate(
                listOfNotNull(événement.titre, événement.description).joinToString(" "),
            )
        val dateIso = date?.toString()
        val clé = "evenement|${HeuristiquesClassification.normaliser(événement.titre)}|" +
            "${HeuristiquesClassification.normaliser(événement.description.orEmpty())}|${événement.date.orEmpty()}"
        (cache.obtenir(clé) as? DécisionCachee.Événement)?.let {
            return DecisionEvenement(événement.id, it.catégorie, it.confiance, dateIso, it.origine)
        }
        val décision = déciderÉvénement(événement, dateIso)
        cache.enregistrer(
            clé,
            DécisionCachee.Événement(décision.categorie, décision.confiance, décision.date, décision.origine),
        )
        return décision.copy(id = événement.id, date = dateIso)
    }

    private suspend fun déciderÉvénement(événement: EvenementAClasser, dateIso: String?): DecisionEvenement {
        val choix = listOf("Réunion", "Sortie", "Vacances", "Examens", "Sport", "Culture", "Administration", "Autre")
        val état = "Titre : ${événement.titre}\nDescription : ${événement.description.orEmpty().take(800)}\n" +
            "Date : ${événement.date.orEmpty()}"
        val réponse = if (jev.disponible) {
            parallélisme.withPermit {
                jev.decision(état, "Dans quelle catégorie classer cet événement scolaire ?", choix)
            }
        } else {
            null
        }
        if (réponse != null) {
            val catégorie = choix.firstOrNull { it.equals(réponse.label, ignoreCase = true) }
            if (catégorie != null && réponse.confiance >= SEUIL_CONFIANCE_JEV) {
                return DecisionEvenement(événement.id, catégorie, réponse.confiance, dateIso, "Jev")
            }
        }
        val catégorie = HeuristiquesClassification.catégorie(événement.titre, événement.description)
        return DecisionEvenement(événement.id, catégorie, 0.6, dateIso, "Heuristique")
    }
}
