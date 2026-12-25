package school.greenwood.community

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.response.respondFile
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.http.content.PartData
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.HexFormat
import java.util.UUID
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

// — Comptes à jetons de mots (« eagle-smell-bootlace-… ») --------------------

/** Mots courts, sans accent, parmi lesquels le jeton est tiré. La liste est
 *  volontairement petite (243 = 3^5) : six mots donnent 3^30 ≈ 2×10^14
 *  combinaisons, largement assez pour l'école tout en restant mémorisable. */
val MOTS = listOf(
    "eagle", "smell", "bootlace", "hypnoses", "saddlebag", "bunkhouse",
    "amber", "anchor", "apple", "arrow", "autumn", "badge", "bagpipe", "baker",
    "bamboo", "banner", "barn", "basin", "beacon", "beaver", "beetle", "bell",
    "bench", "berry", "bike", "birch", "bishop", "bison", "blade", "blanket",
    "blossom", "board", "bobcat", "bonfire", "borax", "bottle", "boulder",
    "bounce", "brave", "bread", "bridge", "bronze", "brook", "brush", "bucket",
    "buffalo", "bugle", "bundle", "burrow", "butter", "cabin", "cable", "cactus",
    "camel", "camera", "campus", "candle", "canoe", "canvas", "canyon", "cargo",
    "carpet", "carrot", "castle", "cattle", "cedar", "cello", "chalk", "cherry",
    "chess", "chief", "chili", "chimney", "chipmunk", "cider", "cinema", "circle",
    "citrus", "clover", "cobalt", "comet", "compass", "copper", "coral", "cotton",
    "cougar", "crayon", "creek", "cricket", "crisp", "crown", "crystal", "cupola",
    "curtain", "daisy", "damper", "dandy", "dawn", "deck", "delta", "denim",
    "desert", "dewdrop", "diamond", "diesel", "dingo", "dolphin", "domino",
    "donkey", "dove", "dragon", "drawer", "drift", "drum", "duck", "dune",
    "dwarf", "easel", "ember", "engine", "escrow", "fable", "falcon", "fanfare",
    "farm", "feather", "fence", "fern", "fiddle", "fig", "filter", "finch",
    "finger", "fjord", "flag", "flame", "flamingo", "flannel", "flask", "fleet",
    "flint", "flower", "flute", "foam", "forest", "forge", "fossil", "fountain",
    "fox", "freight", "frost", "fruit", "furnace", "gadget", "galaxy", "gallery",
    "garlic", "gazelle", "gecko", "geyser", "ginger", "glacier", "glass",
    "glider", "glove", "goat", "gold", "gopher", "granite", "grape", "gravel",
    "green", "grove", "guitar", "gully", "gum", "gust", "gym", "hall", "hamlet",
    "hammer", "hammock", "harbor", "harmony", "harvest", "hawk", "hazel",
    "heather", "hedge", "helmet", "heron", "hexagon", "hickory", "hill",
    "hinge", "hobby", "hollow", "honey", "hood", "hornet", "horizon", "hurdle",
    "husk", "igloo", "impala", "indent", "ingot", "inlet", "iris", "iron",
    "island", "ivory", "ivy", "jacket", "jade", "jaguar", "jasmine", "jasper",
    "jetty", "jewel", "jigsaw", "jingle", "jolly", "jotter", "joule", "joyful",
    "jumble", "jungle", "juniper", "kayak", "kernel", "keystone", "kettle",
    "keyboard", "kilt", "kimono", "kindle", "kingfisher", "kiosk", "kitten",
    "kiwi", "knapsack", "knight", "koala", "krill", "label", "ladder", "ladle",
    "lagoon", "lake", "lamp", "lantern", "larch", "laser", "lattice", "laurel",
    "lavender", "leaf", "ledger", "legend", "lemon", "lens", "leopard", "lever",
    "lichen", "lilac", "lily", "limber", "linen", "lion", "lizard", "llama",
    "loaf", "lobster", "locket", "locust", "loft", "log", "loop", "lotus",
    "lumber", "lunar", "lupin", "lynx", "lyre", "macaw", "magnet", "mahogany",
    "maize", "mallet", "mango", "mantis", "maple", "marble", "marginal",
    "marlin", "marsh", "mascot", "mason", "mastiff", "meadow", "medal",
    "melody", "melon", "mentor", "mercury", "mesa", "meteor", "mimosa",
    "mineral", "mint", "mirror", "mist", "mitten", "moat", "model", "mole",
    "monarch", "monsoon", "moral", "morsel", "mosaic", "moss", "moth",
    "motif", "mountain", "mouse", "muffin", "mulberry", "mural", "musket",
    "mustard", "myrtle", "napkin", "narrow", "nectar", "needle", "nest",
    "nettle", "nickel", "nimble", "noble", "nomad", "noodle", "north",
    "notch", "nugget", "nutmeg", "oak", "oasis", "oat", "oblong", "ocelot",
    "octave", "octopus", "ogle", "oil", "olive", "onyx", "opal", "orbit",
    "orchard", "orchid", "oregano", "osprey", "ostrich", "otter", "ounce",
    "outfit", "oval", "oven", "owl", "oxide", "oyster", "paddle", "pagoda",
    "painter", "palace", "palm", "pancake", "panther", "papaya", "paprika",
    "papyrus", "parade", "parcel", "park", "parsley", "pastel", "pasture",
    "pattern", "peach", "peacock", "peanut", "pearl", "pebble", "pelican",
    "pencil", "penguin", "peony", "pepper", "perfume", "petal", "pewter",
    "phantom", "phone", "photo", "piano", "pickle", "pigeon", "pigment",
    "pillar", "pillow", "pilot", "pine", "pinto", "pioneer", "pistol",
    "pivot", "pixel", "plaid", "planet", "plank", "plant", "plateau",
    "plaza", "pledge", "plum", "plume", "plunder", "pocket", "podium",
    "polar", "polka", "pomelo", "poncho", "poplar", "poppy", "porch",
    "portal", "postage", "potato", "pouch", "powder", "prairie", "pretzel",
    "prism", "profile", "promenade", "prune", "puddle", "puffin", "pulpit",
    "pumpkin", "puppet", "purpose", "puzzle", "pyramid", "qualm", "quarry",
    "quartz", "queen", "quench", "quibble", "quilt", "quince", "quinine",
    "quirk", "quiver", "quorum", "rabbit", "raccoon", "radish", "rafter",
    "rail", "rainbow", "raisin", "rampart", "ranch", "random", "ranger",
    "raspberry", "ratatouille", "raven", "ravine", "razor", "rebel",
    "redwood", "reef", "relic", "remnant", "rendezvous", "reptile", "resin",
    "rhubarb", "ribbon", "ridge", "rifle", "rincon", "ripple", "riser",
    "rivet", "roadrunner", "roast", "robin", "rocket", "rodeo", "rogue",
    "roman", "rooster", "root", "rope", "rose", "roster", "rugged", "ruin",
    "rumble", "runner", "rural", "russet", "rustic", "saddle", "safari",
    "saffron", "sage", "sailboat", "salad", "salmon", "salsa", "salt",
    "salute", "sample", "sandal", "sapphire", "sardine", "sash", "satin",
    "saucepan", "scaffold", "scallop", "scepter", "scheme", "scholar",
    "school", "scoop", "scorpion", "scout", "scrapbook", "screen", "screw",
    "script", "scroll", "sculpture", "seagull", "seal", "season", "sequin",
    "sequoia", "sermon", "sesame", "shallow", "shamrock", "shark", "shawl",
    "sheep", "sheet", "shelf", "sheriff", "shimmer", "ship", "shrimp",
    "shrub", "shutter", "sierra", "siesta", "signal", "silica", "silk",
    "silhouette", "silo", "silver", "siren", "sketch", "skillet", "sky",
    "slate", "sled", "sleeve", "slalom", "sleet", "slim", "slogan", "sloop",
    "slug", "smoke", "snack", "snapper", "snapshot", "sneaker", "snow",
    "soap", "soccer", "socket", "soda", "sofa", "solar", "soldier", "sombrero",
    "sonnet", "soot", "soprano", "sorbet", "sound", "soup", "soybean",
    "space", "spade", "spaniel", "sparkle", "sparrow", "spatula", "spawn",
    "speech", "sphere", "spice", "spider", "spike", "spinach", "spiral",
    "spire", "splash", "sponge", "spool", "spoon", "spore", "spray",
    "sprig", "spruce", "spur", "spy", "squall", "square", "squash",
    "squid", "stable", "stadium", "staff", "stage", "stair", "stamp",
    "stand", "staple", "starch", "starling", "statue", "steed", "steel",
    "stem", "steppe", "stereo", "stern", "stew", "sticker", "stipule",
    "stirrup", "stock", "stole", "stomp", "stool", "stove", "strap",
    "straw", "stream", "street", "strudel", "stucco", "studio", "study",
    "stump", "stunt", "stylish", "suede", "sugar", "suitcase", "sulfur",
    "summer", "sundial", "sunflower", "surf", "swallow", "swamp", "swan",
    "sweater", "swift", "swimmer", "switch", "sword", "sycamore", "symbol",
    "syntax", "syrup", "table", "tackle", "taco", "tailor", "talent",
    "tandem", "tangent", "tanker", "tapestry", "tapioca", "tarpaulin",
    "tassel", "tavern", "teacher", "tempo", "tenant", "tendon", "tenor",
    "tent", "tepee", "terminal", "terrace", "texture", "thaw", "theater",
    "theme", "thicket", "thimble", "thistle", "thorn", "thread", "threat",
    "throne", "thumb", "thunder", "ticket", "tidal", "tiger", "timber",
    "timpani", "tinder", "tinsel", "tint", "tipple", "tire", "titanium",
    "toffee", "tofu", "toilet", "token", "tomato", "tonic", "tool",
    "topaz", "topple", "torch", "tornado", "torrent", "toucan", "touch",
    "towel", "tower", "trace", "track", "trailer", "train", "tram",
    "tranquil", "travel", "tray", "treble", "trellis", "tremor", "trench",
    "triangle", "tribune", "trident", "trilogy", "trinket", "trio",
    "triple", "trivet", "trolley", "trombone", "trophy", "tropic",
    "trout", "truck", "truffle", "trumpet", "trunk", "trust", "truth",
    "tryst", "tuba", "tucker", "tulip", "tumble", "tundra", "tunic",
    "tunnel", "turbine", "turkey", "turnip", "turtle", "tusk", "tutor",
    "tweezers", "twilight", "twine", "twist", "typist", "ukulele",
    "umber", "umpire", "uncle", "under", "unfold", "unicorn", "unify",
    "union", "unique", "unison", "unity", "unjust", "unrest", "unroll",
    "unseen", "untie", "unwrap", "upbeat", "uphill", "upland", "uplift",
    "upper", "uproar", "upset", "uptown", "upward", "urban", "urchin",
    "urgent", "usable", "useful", "usher", "usual", "utensil", "utility",
    "utmost", "utter", "vacant", "vagrant", "valley", "valor", "value",
    "valve", "vandal", "vane", "vanilla", "vant", "vapor", "variant",
    "vault", "vector", "velvet", "vendor", "venture", "venue", "verbal",
    "verdict", "vermin", "verses", "vessel", "vest", "veteran", "veto",
    "vexing", "viable", "vibrant", "victory", "video", "viewer",
    "vigor", "viking", "village", "vine", "vinyl", "violet", "violin",
    "virtue", "visa", "vision", "visit", "vista", "visual", "vital",
    "vivid", "vixen", "vocal", "vodka", "vogue", "voice", "volume",
    "voter", "voucher", "vowel", "voyage", "waffle", "wagon", "walnut",
    "walrus", "wand", "warder", "warfare", "warmth", "warrior", "washer",
    "wasabi", "watch", "water", "wattle", "wax", "weasel", "weather",
    "weave", "wedding", "wedge", "weed", "weekend", "weevil", "welcome",
    "welfare", "western", "whale", "wheat", "wheel", "whimsy", "whisker",
    "whiskey", "whistle", "white", "wicker", "widget", "wield", "wildcat",
    "willow", "winch", "window", "winner", "winter", "wisdom", "wisent",
    "wisteria", "wizard", "wolf", "wombat", "wonder", "wooden", "wool",
    "word", "work", "world", "worth", "wound", "woven", "wrangle",
    "wreath", "wren", "wrench", "wrinkle", "writer", "yacht", "yam",
    "yard", "yarn", "yawning", "yearling", "yeast", "yellow", "yeoman",
    "yield", "yodel", "yogurt", "yoke", "yolk", "young", "yucca",
    "yummy", "zander", "zeal", "zebra", "zenith", "zephyr", "zeppelin",
    "zest", "zigzag", "zinc", "zinnia", "zircon", "zodiac", "zombie",
    "zoning", "zoo", "zoom",
)

private val aléa = SecureRandom()

/** Tire six mots distincts et les joint par des tirets. */
fun générerJeton(): String {
    val choisis = MOTS.toMutableList()
    val mots = buildList {
        repeat(6) {
            val i = aléa.nextInt(choisis.size)
            add(choisis.removeAt(i))
        }
    }
    return mots.joinToString("-")
}

// — Modèles -----------------------------------------------------------------

@Serializable
data class Devoir(
    val id: Long,
    val auteur: String,          // jeton de mots du parent
    val matière: String,
    val contenu: String,         // description du devoir suggéré
    val dateRemise: String? = null,
    val votes: Int = 0,
    val crééÀ: Long,
)

/** Identifiant pseudonyme stable d'un auteur : les listes publiques le
 *  portent à la place du jeton, ce qui permet de reconnaître les
 *  contributions d'un même compte sans jamais le rendre lisible — l'empreinte
 *  tronquée ne se renverse pas dans la pratique (≈ 2×10^14 jetons possibles). */
fun auteurId(jeton: String): String =
    HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(jeton.toByteArray(Charsets.UTF_8)))
        .take(16)

/** Vue publique d'un devoir : le jeton de l'auteur n'en fait jamais partie,
 *  il permettrait d'identifier (et de deviner) un compte. */
@Serializable
data class DevoirPublic(
    val id: Long,
    val auteurId: String,
    val matière: String,
    val contenu: String,
    val dateRemise: String? = null,
    val votes: Int,               // sans défaut : toujours sérialisé, même à 0
    val crééÀ: Long,
    val piècesJointes: List<PièceJointePublic> = emptyList(),
)

@Serializable
data class PièceJointePublic(
    val id: String,
    val nom: String,
    val type: String,
    val taille: Long,
    val url: String,
)

fun Devoir.public(pièces: List<PièceJointePublic> = emptyList()) =
    DevoirPublic(id, auteurId(auteur), matière, contenu, dateRemise, votes, crééÀ, pièces)

@Serializable
data class DevoirEntrée(val matière: String, val contenu: String, val dateRemise: String? = null)

@Serializable
data class Vote(val vote: Int)   // +1 ou -1

@Serializable
data class Problème(
    val id: Long,
    val auteur: String,
    val description: String,     // problème signalé dans l'emploi du temps
    val date: String,            // date concernée (ISO)
    val crééÀ: Long,
)

@Serializable
data class ProblèmeEntrée(val description: String, val date: String)

// — Événements communautaires ------------------------------------------------

/** Catégorie attribuée à un événement qui n'en précise pas. */
const val CATÉGORIE_PAR_DÉFAUT = "Autre"

/** Événement communautaire (réunion, sortie, conseil de classe…). Le titre
 *  est borné à 120 caractères, la description à 1000, la catégorie à 40. */
@Serializable
data class Événement(
    val id: Long,
    val auteur: String,
    val titre: String,
    val description: String = "",
    val catégorie: String = CATÉGORIE_PAR_DÉFAUT,
    val date: String,            // date de l'événement (AAAA-MM-JJ)
    val crééÀ: Long,
)

/** Vue publique d'un événement : le jeton de l'auteur n'en fait jamais
 *  partie, seul son identifiant pseudonyme y figure. Les noms des champs
 *  suivent ceux de l'API (`categorie`, `creeA`), sans accent. */
@Serializable
data class ÉvénementPublic(
    val id: Long,
    val auteurId: String,
    val titre: String,
    val description: String,
    val categorie: String,
    val date: String,
    val creeA: Long,
)

fun Événement.public() =
    ÉvénementPublic(id, auteurId(auteur), titre, description, catégorie, date, crééÀ)

@Serializable
data class ÉvénementEntrée(
    val titre: String,
    val description: String? = null,
    val categorie: String? = null,
    val date: String,
)

/** Corps d'erreur du relais JEV, tel que le client l'attend : `{"erreur":…}`. */
@Serializable
data class ErreurJev(val erreur: String)

/** États d'un signalement d'emploi du temps, sans accent comme les routes. */
const val ÉTAT_OUVERT = "ouvert"
const val ÉTAT_RÉSOLU = "résolu"

/** Un signalement est « résolu » dès qu'une correction lui est rattachée :
 *  l'état n'est jamais stocké, il est déduit à chaque lecture. */
fun Problème.état(résolu: Boolean) = if (résolu) ÉTAT_RÉSOLU else ÉTAT_OUVERT

/** Un signalement d'emploi du temps et l'état déduit qui l'accompagne. */
data class ProblèmeAvecÉtat(val problème: Problème, val résolu: Boolean) {
    fun public() = problème.public(résolu)
}

/** Vue publique d'un signalement : le jeton de l'auteur n'en fait jamais
 *  partie, seul son identifiant pseudonyme y figure. */
@Serializable
data class ProblèmePublic(
    val id: Long,
    val auteurId: String,
    val description: String,
    val date: String,            // date concernée (ISO)
    val état: String,            // ouvert ou résolu, déduit des corrections
    val crééÀ: Long,
)

fun Problème.public(résolu: Boolean = false) =
    ProblèmePublic(id, auteurId(auteur), description, date, état(résolu), crééÀ)

@Serializable
data class Correction(
    val id: Long,
    val auteur: String,
    val problèmeId: Long? = null, // signalement corrigé, le cas échéant
    val description: String,      // emploi du temps corrigé proposé
    val date: String,
    val crééÀ: Long,
)

/** Vue publique d'une correction : le jeton de l'auteur n'en fait jamais
 *  partie, seul son identifiant pseudonyme y figure. */
@Serializable
data class CorrectionPublic(
    val id: Long,
    val auteurId: String,
    val problèmeId: Long? = null,
    val description: String,
    val date: String,
    val crééÀ: Long,
)

fun Correction.public() = CorrectionPublic(id, auteurId(auteur), problèmeId, description, date, crééÀ)

@Serializable
data class CorrectionEntrée(val problèmeId: Long? = null, val description: String, val date: String)

/** Compte nouvellement créé : le jeton, et la version de la notice à afficher
 *  avant la première écriture. Sans défaut, sinon `encodeDefaults` la tait. */
@Serializable
data class Compte(val jeton: String, val mentionsVersion: String)

/** Signalement d'abus : un contenu (devoir, problème ou correction) est
 *  signalé à la modération. */
@Serializable
data class Signalement(
    val id: Long,
    val auteur: String,        // jeton du signalant
    val cible: String,         // « devoir », « probleme » ou « correction »
    val cibleId: Long,
    val raison: String,
    val crééÀ: Long,
)

/** Vue publique d'un signalement : le jeton du signalant n'en fait jamais
 *  partie, au même titre que celui de l'auteur d'un contenu. */
@Serializable
data class SignalementPublic(
    val id: Long,
    val cible: String,
    val cibleId: Long,
    val raison: String,
    val crééÀ: Long,
)

fun Signalement.public() = SignalementPublic(id, cible, cibleId, raison, crééÀ)

@Serializable
data class SignalementEntrée(val cible: String, val cibleId: Long, val raison: String)

/** Cibles qu'un signalement peut viser, sans accent comme les routes. */
val CIBLES = setOf("devoir", "probleme", "correction")

// — API ---------------------------------------------------------------------

private val now: Long get() = System.currentTimeMillis()

// — Limitation de débit ------------------------------------------------------

/** Taille maximale d'un corps de requête : au-delà, réponse 413. Le serveur
 *  ne doit jamais retenir en mémoire un corps qu'il va rejeter. */
const val TAILLE_CORPS_MAXIMALE = 10 * 1024

/** Service de décisions JEV : le serveur relaie le corps brut, avec sa propre
 *  clé « JEV_API_KEY », sans jamais exposer celle-ci au client. */
const val URL_JEV_PAR_DÉFAUT = "https://iajev.com/api/v1/decisions/run"
const val URL_OPENCODE_JEV_PAR_DÉFAUT = "https://opencode.ai/inference/go/systemone/v1/systemone"
const val MODÈLE_OPENCODE_JEV_PAR_DÉFAUT = "jev-1.14"
private const val DÉLAI_JEV_MS = 15_000L

/** Traduit la requête de l'app (`state`, `question`, `choices`) au format
 *  System One d'OpenCode Go (question de type `choice`). */
internal fun corpsOpenCodeJev(corps: ByteArray, modèle: String): String? {
    val racine = runCatching { Json.parseToJsonElement(corps.decodeToString()).jsonObject }.getOrNull() ?: return null
    val état = racine["state"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
    val question = racine["question"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: "Choisis la meilleure option."
    val choix = (racine["choices"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { c -> c.isNotBlank() } }
        .orEmpty()
    if (choix.size < 2) return null
    val critères = buildJsonObject { choix.forEach { put(it, JsonPrimitive(it)) } }
    return buildJsonObject {
        put("model", JsonPrimitive(modèle))
        put("state", JsonPrimitive(état))
        put("questions", buildJsonObject {
            put("decision", buildJsonObject {
                put("type", JsonPrimitive("choice"))
                put("instructions", JsonPrimitive(question))
                put("criteria", critères)
            })
        })
    }.toString()
}

/** Traduit la réponse System One (`answers.decision`) vers le format attendu
 *  par l'app (`label`, `confidence`, `probabilities`). */
internal fun réponseOpenCodeJev(texte: String): String? {
    val racine = runCatching { Json.parseToJsonElement(texte).jsonObject }.getOrNull() ?: return null
    val décision = (racine["answers"] as? JsonObject)?.get("decision")?.jsonObject ?: return null
    val choix = décision["choice"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
    val probabilités = décision["probabilities"] as? JsonObject
    val confiance = décision["confidence"]?.jsonPrimitive?.doubleOrNull
        ?: probabilités?.get(choix)?.jsonPrimitive?.doubleOrNull
        ?: 0.0
    return buildJsonObject {
        put("label", JsonPrimitive(choix))
        put("confidence", JsonPrimitive(confiance))
        if (probabilités != null) put("probabilities", probabilités)
    }.toString()
}

/** Seuils de limitation de débit, surchargeables dans les tests. */
data class Limites(
    val écritureParJeton: Int = 30,      // écritures / minute / jeton
    val écritureParIP: Int = 60,         // écritures / minute / IP
    val inscriptionParMinute: Int = 10,  // comptes / minute / IP
    val inscriptionParJour: Int = 100,   // comptes / 24 h / IP
)

// — CORS ---------------------------------------------------------------------

/** Origines autorisées à appeler le serveur depuis un navigateur, lues dans
 *  « GWS_ORIGINS » : une liste d'origines (`https://host[:port]`) séparées
 *  par des virgules, des points-virgules ou des espaces. Sans variable — ou
 *  avec une valeur vide — aucune origine n'est autorisée : le serveur n'est
 *  pas une API publique, on n'ouvre le cross-origin que sur demande. */
fun originesAutorisées(valeur: String? = System.getenv("GWS_ORIGINS")): List<String> =
    valeur.orEmpty()
        .split(',', ';', ' ', '\n', '\t')
        .map { it.trim().trimEnd('/') }
        .filter { it.isNotEmpty() }
        .distinct()

// — Tri, filtres et pagination des listes publiques -------------------------

/** Paramètre de requête mal formé : la route l'abandonne et `StatusPages`
 *  répond 400 Bad Request. */
class ParamètreInvalide(message: String) : Exception(message)

/** Pages bornées : la réponse d'une liste ne doit jamais croître
 *  indéfiniment à mesure que l'on écrit. */
const val LIMITE_PAR_DÉFAUT = 50
const val LIMITE_MAXIMALE = 500

/** Tris disponibles sur les devoirs, valeur de `?tri=` sans accent. Le tri
 *  lui-même est délégué à SQLite :
 *  - « votes » : les plus votés d'abord, puis les plus récents ;
 *  - « recent » : les plus récents d'abord.
 *  Les ex æquo suivent l'identifiant, donc l'ordre d'insertion — jamais
 *  stable au hasard. */
val TRIS_DEVOIRS = setOf("votes", "recent")

/** Valeurs acceptées par `?etat=`, sans accent : la comparaison se fait
 *  après normalisation, comme pour tous les paramètres d'énumération. */
val ÉTATS = setOf(ÉTAT_OUVERT.normalisé(), ÉTAT_RÉSOLU.normalisé())

/** Comparaison sans casse ni accent : « Récent », « recent » et « RECENT »
 *  désignent le même tri, « Maths » et « MATHS » la même matière. */
fun String.normalisé(): String =
    Normalizer.normalize(this, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase()

/** Premier paramètre de requête non vide parmi [noms] ; l'accent du nom est
 *  facultatif côté client (« matière » ou « matiere »). */
private fun io.ktor.server.routing.RoutingCall.paramètre(vararg noms: String): String? =
    noms.firstNotNullOfOrNull { nom ->
        request.queryParameters[nom]?.trim()?.takeIf { it.isNotEmpty() }
    }

/** Paramètre entier, [défaut] s'il est absent ; hors bornes ou non entier →
 *  400. */
private fun io.ktor.server.routing.RoutingCall.entier(
    vararg noms: String,
    défaut: Int,
    min: Int = 0,
    max: Int = Int.MAX_VALUE,
): Int {
    val brut = paramètre(*noms) ?: return défaut
    val valeur = brut.toIntOrNull() ?: throw ParamètreInvalide("${noms.first()} invalide : $brut")
    if (valeur < min || valeur > max) {
        throw ParamètreInvalide("${noms.first()} hors bornes ($min à $max)")
    }
    return valeur
}

/** Paramètre entier optionnel : absent = aucun filtre, mal formé = 400. */
private fun io.ktor.server.routing.RoutingCall.entierOptionnel(
    vararg noms: String,
    min: Long = 0,
    max: Long = Long.MAX_VALUE,
): Long? {
    val brut = paramètre(*noms) ?: return null
    val valeur = brut.toLongOrNull() ?: throw ParamètreInvalide("${noms.first()} invalide : $brut")
    if (valeur < min || valeur > max) {
        throw ParamètreInvalide("${noms.first()} hors bornes ($min à $max)")
    }
    return valeur
}

/** Date ISO `AAAA-MM-JJ` réellement existante (2027-02-30 est refusée). */
private val FORMAT_DATE = Regex("""\d{4}-\d{2}-\d{2}""")

fun dateValide(valeur: String): Boolean =
    FORMAT_DATE.matches(valeur) && runCatching { java.time.LocalDate.parse(valeur) }.isSuccess

/** `?depuis=` : époque en millisecondes ; une valeur plus petite que 10^11 —
 *  atteinte en secondes jusqu'en 5138, en millisecondes seulement depuis
 *  mars 1973 — est prise pour des secondes. */
private fun Long.enMillisecondes() = if (this < 100_000_000_000L) this * 1000 else this
private const val LIMITE_PIECE_JOINTE = 5 * 1024 * 1024

fun Application.module(
    stockage: Stockage,
    jetonAdmin: String? = System.getenv("GWS_ADMIN_TOKEN"),
    limites: Limites = Limites(),
    origines: Collection<String> = originesAutorisées(),
    jevApiKey: String? = System.getenv("JEV_API_KEY"),
    jevUrl: String = URL_JEV_PAR_DÉFAUT,
    opencodeApiKey: String? = System.getenv("OPENCODE_API_KEY"),
    opencodeJevUrl: String = URL_OPENCODE_JEV_PAR_DÉFAUT,
    opencodeJevModel: String = System.getenv("OPENCODE_JEV_MODEL") ?: MODÈLE_OPENCODE_JEV_PAR_DÉFAUT,
) {
    install(ContentNegotiation) { json() }

    // Client HTTP du relais JEV : délai de connexion borné, comme le délai
    // de réponse de chaque requête (15 s au total).
    val clientJev: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(DÉLAI_JEV_MS))
        .build()
    val decideurJev = DecideurJev(
        opencodeApiKey = opencodeApiKey,
        opencodeJevUrl = opencodeJevUrl,
        opencodeJevModel = opencodeJevModel,
        jevApiKey = jevApiKey,
        jevUrl = jevUrl,
        client = clientJev,
    )
    val classifieur = ClassifieurServeur(decideurJev)

    // Un paramètre de requête mal formé (`?limite=vingt`) ne doit pas
    // déclencher une 500 : la route l'abandonne en lançant ParamètreInvalide.
    install(StatusPages) {
        exception<ParamètreInvalide> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, cause.message ?: "paramètre invalide")
        }
    }

    // Un appel de navigateur depuis une autre origine (application parente,
    // portail élève, page statique hébergée ailleurs) déclenche un pré-vol
    // OPTIONS : sans ce plugin il recevait 404, et sans en-tête
    // Access-Control-Allow-Origin la réponse était rejetée côté client.
    install(CORS) {
        val autorisées = origines.toSet()
        if (autorisées.isNotEmpty()) allowOrigins { it in autorisées }
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Delete)
        // Content-Type aussi : le plugin le signale alors comme non simple,
        // condition pour que « application/json » soit accepté au pré-vol.
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
        // Sans cette ligne un navigateur externe ne peut pas lire le nombre
        // d'éléments d'une liste, l'en-tête restant masqué par défaut.
        exposeHeader(HttpHeaders.XTotalCount)
        allowCredentials = false   // authentification par jeton, jamais par cookie
    }

    install(RateLimit) {
        // Écritures : un budget par jeton (ou par IP, faute de jeton), puis un
        // plafond global par IP qui les englobe tous — derrière un NAT, toute
        // une école partage la même adresse mais peut aussi être visée d'un
        // seul trait.
        register(RateLimitName("ecriture")) {
            rateLimiter(limit = limites.écritureParJeton, refillPeriod = 1.minutes)
            requestKey { call ->
                jetonDans(call.request.headers["Authorization"]) ?: call.request.origin.remoteHost
            }
        }
        register(RateLimitName("ecriture-ip")) {
            rateLimiter(limit = limites.écritureParIP, refillPeriod = 1.minutes)
            requestKey { call -> call.request.origin.remoteHost }
        }
        // Inscription : POST /compte est la route la plus abusable — un script
        // y crée gratuitement des jetons. Rafale bornée à la minute, puis
        // budget quotidien, tous deux par IP.
        register(RateLimitName("inscription-rafale")) {
            rateLimiter(limit = limites.inscriptionParMinute, refillPeriod = 1.minutes)
            requestKey { call -> call.request.origin.remoteHost }
        }
        register(RateLimitName("inscription-jour")) {
            rateLimiter(limit = limites.inscriptionParJour, refillPeriod = 24.hours)
            requestKey { call -> call.request.origin.remoteHost }
        }
    }

    routing {
        get("/health") { call.respondText("OK") }

        // Relais des décisions JEV : route publique (aucun jeton utilisateur),
        // le serveur porte sa propre clé. OpenCode Go (System One) est utilisé
        // quand OPENCODE_API_KEY est configurée ; sinon l'ancien relais iajev.com
        // reste disponible avec JEV_API_KEY. Le corps est borné à 10 Ko ; ni la
        // clé ni le corps ne sont journalisés.
        post("/ia/decisions") {
            if (opencodeApiKey.isNullOrBlank() && jevApiKey.isNullOrBlank()) {
                return@post call.respond(HttpStatusCode.ServiceUnavailable, ErreurJev("OPENCODE_API_KEY non configurée"))
            }
            val corps = call.lireCorpsBrut() ?: return@post
            val depuisOpenCode = !opencodeApiKey.isNullOrBlank()
            val urlAppel: String
            val cléAppel: String
            val corpsAppel: ByteArray
            if (depuisOpenCode) {
                val traduit = corpsOpenCodeJev(corps, opencodeJevModel)
                    ?: return@post call.respond(HttpStatusCode.BadRequest, ErreurJev("corps de décision invalide"))
                urlAppel = opencodeJevUrl
                cléAppel = opencodeApiKey.orEmpty()
                corpsAppel = traduit.encodeToByteArray()
            } else {
                urlAppel = jevUrl
                cléAppel = jevApiKey.orEmpty()
                corpsAppel = corps
            }
            val réponse = try {
                val requête = HttpRequest.newBuilder(URI.create(urlAppel))
                    .timeout(Duration.ofMillis(DÉLAI_JEV_MS))
                    .header("Authorization", "Bearer $cléAppel")
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("User-Agent", "gws-community-server/0.1.0")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(corpsAppel))
                    .build()
                withContext(Dispatchers.IO) {
                    clientJev.send(requête, HttpResponse.BodyHandlers.ofString())
                }
            } catch (e: Exception) {
                return@post call.respond(
                    HttpStatusCode.BadGateway,
                    ErreurJev("service JEV injoignable (${e.javaClass.simpleName})"),
                )
            }
            val statut = réponse.statusCode()
            val texte = réponse.body().orEmpty()
            if (depuisOpenCode) {
                if (statut !in 200..299) {
                    return@post call.respond(HttpStatusCode.BadGateway, ErreurJev("service JEV a répondu $statut"))
                }
                val simplifiée = réponseOpenCodeJev(texte)
                    ?: return@post call.respond(
                        HttpStatusCode.BadGateway,
                        ErreurJev("réponse invalide du service JEV (statut $statut)"),
                    )
                return@post call.respondText(simplifiée, ContentType.Application.Json, HttpStatusCode.OK)
            }
            val jsonValide = runCatching { Json.parseToJsonElement(texte) }.isSuccess
            when {
                statut in 200..299 && jsonValide ->
                    call.respondText(texte, ContentType.Application.Json, HttpStatusCode.fromValue(statut))
                statut in 200..299 ->
                    call.respond(HttpStatusCode.BadGateway,
                        ErreurJev("réponse non JSON du service JEV (statut $statut)"))
                else ->
                    call.respond(HttpStatusCode.BadGateway, ErreurJev("service JEV a répondu $statut"))
            }
        }

        // Classification IA côté serveur : l'app envoie des contenus bruts et
        // reçoit des décisions finales (type/catégorie, confiance, origine,
        // date). Jev/System One, seuil de confiance, heuristique de repli,
        // dates et cache vivent ici ; aucune clé ni logique côté client.
        post("/ia/classer") {
            val corps = call.lireCorpsBrut(TAILLE_CLASSIFICATION_MAXIMALE) ?: return@post
            val demande = runCatching {
                jsonClassification.decodeFromString<DemandeClassification>(corps.decodeToString())
            }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest, ErreurJev("corps de classification invalide"))
            if (demande.devoirs.size + demande.evenements.size > LIMITE_ELEMENTS_CLASSIFICATION) {
                return@post call.respond(HttpStatusCode.BadRequest, ErreurJev("trop d'éléments à classer"))
            }
            if (demande.devoirs.any { it.id.isBlank() || it.titre.isBlank() } ||
                demande.evenements.any { it.id.isBlank() || it.titre.isBlank() }
            ) {
                return@post call.respond(HttpStatusCode.BadRequest, ErreurJev("id et titre sont obligatoires"))
            }
            call.respond(classifieur.classer(demande))
        }

        // Mentions légales et politique de confidentialité : publiques, afin
        // que chaque client affiche la notice courante avant la première
        // écriture (la version renvoyée par POST /compte invalide son cache).
        get("/mentions") { call.respond(MENTIONS) }

        // Les lectures ne réécrivent rien : aucune limitation de débit.
        // Suggestions de devoirs — tri, filtres et pagination délégués à SQLite ;
        // la réponse ne porte jamais le jeton de l'auteur, seulement son
        // identifiant pseudonyme (voir #1 et #5).
        get("/devoirs") {
            val tri = (call.paramètre("tri") ?: "votes").normalisé()
            if (tri !in TRIS_DEVOIRS) throw ParamètreInvalide("tri doit valoir votes ou récent")
            val matière = call.paramètre("matière", "matiere")
            val depuis = call.entierOptionnel("depuis")?.enMillisecondes()
            val limite = call.entier("limite", défaut = LIMITE_PAR_DÉFAUT, min = 1, max = LIMITE_MAXIMALE)
            val offset = call.entier("offset", défaut = 0)

            val (page, total) = stockage.devoirs(matière, depuis, tri, offset, limite)
            call.response.header(HttpHeaders.XTotalCount, total.toString())
            call.respond(page.map { it.public(stockage.piècesJointes(it.id)) })
        }

        // Événements communautaires — liste publique triée par date croissante
        // puis par identifiant ; filtres délégués à SQLite, jamais le jeton.
        get("/evenements") {
            val catégorie = call.paramètre("categorie", "catégorie")
            val date = call.paramètre("date")
            if (date != null && !dateValide(date)) {
                throw ParamètreInvalide("date doit être au format AAAA-MM-JJ")
            }
            val depuis = call.entierOptionnel("depuis")?.enMillisecondes()
            val limite = call.entier("limite", défaut = LIMITE_PAR_DÉFAUT, min = 1, max = LIMITE_MAXIMALE)
            val offset = call.entier("offset", défaut = 0)

            val (page, total) = stockage.événements(catégorie, date, depuis, offset, limite)
            call.response.header(HttpHeaders.XTotalCount, total.toString())
            call.respond(page.map { it.public() })
        }

        // Signalements d'emploi du temps — filtrables par date et par état ;
        // « résolu » signale au moins une correction rattachée au problème,
        // état calculé à la lecture, jamais stocké.
        get("/edt/problemes") {
            val date = call.paramètre("date")
            val état = call.paramètre("etat", "état")?.normalisé()
            if (état != null && état !in ÉTATS) {
                throw ParamètreInvalide("etat doit valoir ouvert ou résolu")
            }
            val depuis = call.entierOptionnel("depuis")?.enMillisecondes()
            val limite = call.entier("limite", défaut = LIMITE_PAR_DÉFAUT, min = 1, max = LIMITE_MAXIMALE)
            val offset = call.entier("offset", défaut = 0)

            val (page, total) = stockage.problèmes(
                date, état?.let { it == ÉTAT_RÉSOLU.normalisé() }, depuis, offset, limite,
            )
            call.response.header(HttpHeaders.XTotalCount, total.toString())
            call.respond(page.map { it.public() })
        }

        // Corrections proposées pour l'emploi du temps — filtrables par
        // signalement rattaché et par date.
        get("/edt/corrections") {
            val problèmeId = call.entierOptionnel("problèmeId", "problemeId", min = 1)
            val date = call.paramètre("date")
            val depuis = call.entierOptionnel("depuis")?.enMillisecondes()
            val limite = call.entier("limite", défaut = LIMITE_PAR_DÉFAUT, min = 1, max = LIMITE_MAXIMALE)
            val offset = call.entier("offset", défaut = 0)

            val (page, total) = stockage.corrections(problèmeId, date, depuis, offset, limite)
            call.response.header(HttpHeaders.XTotalCount, total.toString())
            call.respond(page.map { it.public() })
        }

        // Signalements d'abus : un contenu est signalé à la modération, qui
        // peut ensuite le supprimer. Le jeton du signalant reste secret.
        get("/signalements") { call.respond(stockage.signalements().map { it.public() }) }

        // Inscription : rafale à la minute puis budget quotidien, par IP.
        rateLimit(RateLimitName("inscription-rafale")) {
            rateLimit(RateLimitName("inscription-jour")) {
                // Inscription : le serveur attribue un jeton de mots — aucun nom,
                // aucune donnée personnelle ne transite jamais.
                post("/compte") {
                    val jeton = générerJeton()
                    stockage.créerCompte(jeton)
                    call.respond(HttpStatusCode.Created, Compte(jeton, MENTIONS.version))
                }
            }
        }

        // Écritures : budget par jeton, puis plafond par IP qui les englobe.
        rateLimit(RateLimitName("ecriture")) {
            rateLimit(RateLimitName("ecriture-ip")) {
                // Révocation : le jeton cesse d'exister et ne peut plus rien écrire.
                // Le contenu qu'il a publié reste en place, supprimable ensuite par la
                // modération — un jeton révoqué ne peut plus agir, ni même se
                // supprimer lui-même.
                delete("/compte") {
                    val jeton = call.jeton() ?: return@delete call.respond(HttpStatusCode.Unauthorized, "Jeton requis")
                    if (!stockage.révoquerJeton(jeton)) {
                        return@delete call.respond(HttpStatusCode.Unauthorized, "Jeton inconnu ou révoqué")
                    }
                    call.respond(HttpStatusCode.NoContent)
                }

                post("/devoirs") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@post
                    val entrée = call.recevoirÉcriture<DevoirEntrée>() ?: return@post
                    if (entrée.matière.isBlank() || entrée.contenu.isBlank()) {
                        return@post call.respond(HttpStatusCode.BadRequest, "matière et contenu sont obligatoires")
                    }
                    val devoir = Devoir(
                        id = stockage.id(), auteur = jeton, matière = entrée.matière,
                        contenu = entrée.contenu, dateRemise = entrée.dateRemise, crééÀ = now,
                    )
                    stockage.ajouterDevoir(devoir)
                    call.respond(HttpStatusCode.Created, devoir.public(stockage.piècesJointes(devoir.id)))
                }
                post("/evenements") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@post
                    val entrée = call.recevoirÉcriture<ÉvénementEntrée>() ?: return@post
                    val titre = entrée.titre.trim()
                    if (titre.isBlank()) {
                        return@post call.respond(HttpStatusCode.BadRequest, "titre obligatoire")
                    }
                    if (titre.length > 120) {
                        return@post call.respond(HttpStatusCode.BadRequest, "titre limité à 120 caractères")
                    }
                    val description = entrée.description ?: ""
                    if (description.length > 1000) {
                        return@post call.respond(HttpStatusCode.BadRequest, "description limitée à 1000 caractères")
                    }
                    val catégorie = entrée.categorie?.trim()?.takeIf { it.isNotEmpty() } ?: CATÉGORIE_PAR_DÉFAUT
                    if (catégorie.length > 40) {
                        return@post call.respond(HttpStatusCode.BadRequest, "categorie limitée à 40 caractères")
                    }
                    if (!dateValide(entrée.date)) {
                        return@post call.respond(HttpStatusCode.BadRequest, "date doit être au format AAAA-MM-JJ")
                    }
                    val événement = Événement(
                        id = stockage.id(), auteur = jeton, titre = titre, description = description,
                        catégorie = catégorie, date = entrée.date, crééÀ = now,
                    )
                    stockage.ajouterÉvénement(événement)
                    call.respond(HttpStatusCode.Created, événement.public())
                }
                // Suppression : réservée à l'auteur ou à la modération.
                delete("/evenements/{id}") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@delete
                    val id = call.parameters["id"]?.toLongOrNull()
                        ?: return@delete call.respond(HttpStatusCode.BadRequest, "id invalide")
                    val événement = stockage.événement(id)
                        ?: return@delete call.respond(HttpStatusCode.NotFound, "événement introuvable")
                    if (!peutSupprimer(événement.auteur, jeton, jetonAdmin)) {
                        return@delete call.respond(HttpStatusCode.Forbidden, "seul l'auteur ou la modération peut supprimer cet événement")
                    }
                    stockage.supprimerÉvénement(id)
                    call.respond(HttpStatusCode.NoContent)
                }

                post("/devoirs/{id}/pieces-jointes") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@post
                    val id = call.parameters["id"]?.toLongOrNull()
                        ?: return@post call.respond(HttpStatusCode.BadRequest, "id invalide")
                    val devoir = stockage.devoir(id)
                        ?: return@post call.respond(HttpStatusCode.NotFound, "devoir introuvable")
                    if (!peutSupprimer(devoir.auteur, jeton, jetonAdmin)) {
                        return@post call.respond(HttpStatusCode.Forbidden, "seul l'auteur ou la modération peut ajouter une pièce jointe")
                    }
                    val multipart = call.receiveMultipart(formFieldLimit = LIMITE_PIECE_JOINTE + 65_536L)
                    var reçu: PièceJointePublic? = null
                    var tropGrand = false
                    while (true) {
                        val part = multipart.readPart() ?: break
                        if (part is PartData.FileItem && reçu == null && !tropGrand) {
                            val octets = part.provider().readRemaining(LIMITE_PIECE_JOINTE + 1L).readByteArray()
                            if (octets.size > LIMITE_PIECE_JOINTE) {
                                tropGrand = true
                            } else {
                                val nom = (part.originalFileName ?: "fichier").substringAfterLast('/').substringAfterLast('\\')
                                    .filter { it.code >= 32 && it != '\u007f' }.take(180).ifBlank { "fichier" }
                                val type = part.contentType?.toString()?.take(200) ?: "application/octet-stream"
                                reçu = stockage.ajouterPièceJointe(id, nom, type, octets)
                            }
                        }
                        part.dispose()
                    }
                    if (tropGrand) return@post call.respond(HttpStatusCode.PayloadTooLarge, "fichier limité à 5 Mo")
                    if (reçu == null) return@post call.respond(HttpStatusCode.BadRequest, "champ fichier requis")
                    call.respond(HttpStatusCode.Created, reçu!!)
                }
                get("/devoirs/{id}/pieces-jointes/{pieceId}") {
                    val id = call.parameters["id"]?.toLongOrNull()
                        ?: return@get call.respond(HttpStatusCode.BadRequest, "id invalide")
                    val pieceId = call.parameters["pieceId"] ?: return@get call.respond(HttpStatusCode.BadRequest, "id invalide")
                    val pièce = stockage.pièceJointe(id, pieceId)
                        ?: return@get call.respond(HttpStatusCode.NotFound, "fichier introuvable")
                    val fichier = stockage.fichierPièceJointe(pieceId)
                        ?: return@get call.respond(HttpStatusCode.NotFound, "fichier introuvable")
                    call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${pièce.nom.replace("\\", "_").replace("\"", "_")}\"")
                    call.response.header(HttpHeaders.ContentType, pièce.type)
                    call.respondFile(fichier)
                }
                // Suppression : réservée à l'auteur du jeton ou à la modération.
                delete("/devoirs/{id}") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@delete
                    val id = call.parameters["id"]?.toLongOrNull()
                        ?: return@delete call.respond(HttpStatusCode.BadRequest, "id invalide")
                    val devoir = stockage.devoir(id)
                        ?: return@delete call.respond(HttpStatusCode.NotFound, "devoir introuvable")
                    if (!peutSupprimer(devoir.auteur, jeton, jetonAdmin)) {
                        return@delete call.respond(HttpStatusCode.Forbidden, "seul l'auteur ou la modération peut supprimer ce devoir")
                    }
                    stockage.supprimerDevoir(id)
                    call.respond(HttpStatusCode.NoContent)
                }
                // Un vote par jeton et par devoir : un second vote remplace le premier.
                post("/devoirs/{id}/vote") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@post
                    val id = call.parameters["id"]?.toLongOrNull()
                        ?: return@post call.respond(HttpStatusCode.BadRequest, "id invalide")
                    val vote = (call.recevoirÉcriture<Vote>() ?: return@post).vote
                    if (vote != 1 && vote != -1) {
                        return@post call.respond(HttpStatusCode.BadRequest, "vote doit valoir +1 ou -1")
                    }
                    val devoir = stockage.devoir(id)
                        ?: return@post call.respond(HttpStatusCode.NotFound, "devoir introuvable")
                    if (devoir.auteur == jeton) {
                        return@post call.respond(HttpStatusCode.Forbidden, "on ne vote pas pour sa propre suggestion")
                    }
                    val modifié = stockage.voter(id, jeton, vote)
                        ?: return@post call.respond(HttpStatusCode.NotFound, "devoir introuvable")
                    call.respond(modifié.public(stockage.piècesJointes(modifié.id)))
                }

                post("/edt/problemes") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@post
                    val entrée = call.recevoirÉcriture<ProblèmeEntrée>() ?: return@post
                    if (entrée.description.isBlank() || entrée.date.isBlank()) {
                        return@post call.respond(HttpStatusCode.BadRequest, "description et date sont obligatoires")
                    }
                    val problème = Problème(stockage.id(), jeton, entrée.description, entrée.date, now)
                    stockage.ajouterProblème(problème)
                    call.respond(HttpStatusCode.Created, problème.public())
                }
                delete("/edt/problemes/{id}") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@delete
                    val id = call.parameters["id"]?.toLongOrNull()
                        ?: return@delete call.respond(HttpStatusCode.BadRequest, "id invalide")
                    val problème = stockage.problème(id)
                        ?: return@delete call.respond(HttpStatusCode.NotFound, "problème introuvable")
                    if (!peutSupprimer(problème.auteur, jeton, jetonAdmin)) {
                        return@delete call.respond(HttpStatusCode.Forbidden, "seul l'auteur ou la modération peut supprimer ce signalement")
                    }
                    stockage.supprimerProblème(id)
                    call.respond(HttpStatusCode.NoContent)
                }

                post("/edt/corrections") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@post
                    val entrée = call.recevoirÉcriture<CorrectionEntrée>() ?: return@post
                    if (entrée.description.isBlank() || entrée.date.isBlank()) {
                        return@post call.respond(HttpStatusCode.BadRequest, "description et date sont obligatoires")
                    }
                    entrée.problèmeId?.let { id ->
                        if (stockage.problème(id) == null) {
                            return@post call.respond(HttpStatusCode.BadRequest, "problèmeId $id inconnu")
                        }
                    }
                    val correction = Correction(
                        stockage.id(), jeton, entrée.problèmeId, entrée.description, entrée.date, now,
                    )
                    stockage.ajouterCorrection(correction)
                    call.respond(HttpStatusCode.Created, correction.public())
                }
                delete("/edt/corrections/{id}") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@delete
                    val id = call.parameters["id"]?.toLongOrNull()
                        ?: return@delete call.respond(HttpStatusCode.BadRequest, "id invalide")
                    val correction = stockage.correction(id)
                        ?: return@delete call.respond(HttpStatusCode.NotFound, "correction introuvable")
                    if (!peutSupprimer(correction.auteur, jeton, jetonAdmin)) {
                        return@delete call.respond(HttpStatusCode.Forbidden, "seul l'auteur ou la modération peut supprimer cette correction")
                    }
                    stockage.supprimerCorrection(id)
                    call.respond(HttpStatusCode.NoContent)
                }

                post("/signalements") {
                    val jeton = call.jetonÉcriture(stockage, jetonAdmin) ?: return@post
                    val entrée = call.recevoirÉcriture<SignalementEntrée>() ?: return@post
                    if (entrée.raison.isBlank()) {
                        return@post call.respond(HttpStatusCode.BadRequest, "raison obligatoire")
                    }
                    if (entrée.cible !in CIBLES) {
                        return@post call.respond(
                            HttpStatusCode.BadRequest, "cible doit valoir devoir, probleme ou correction")
                    }
                    val cibleExiste = when (entrée.cible) {
                        "devoir" -> stockage.devoir(entrée.cibleId)
                        "probleme" -> stockage.problème(entrée.cibleId)
                        else -> stockage.correction(entrée.cibleId)
                    }
                    if (cibleExiste == null) {
                        return@post call.respond(
                            HttpStatusCode.NotFound, "${entrée.cible} ${entrée.cibleId} introuvable")
                    }
                    val signalement = stockage.signaler(jeton, entrée.cible, entrée.cibleId, entrée.raison)
                        ?: return@post call.respond(HttpStatusCode.Conflict, "contenu déjà signalé")
                    call.respond(HttpStatusCode.Created, signalement.public())
                }
            }
        }
    }
}

/** Extrait le jeton « Bearer … » d'un en-tête Authorization. */
private fun jetonDans(entête: String?): String? {
    val parties = entête?.split(' ', limit = 2) ?: return null
    return if (parties.size == 2 && parties[0] == "Bearer" && parties[1].isNotBlank()) parties[1].trim() else null
}

/** Extrait le jeton « Bearer … » de l'en-tête Authorization. */
private fun io.ktor.server.routing.RoutingCall.jeton(): String? =
    jetonDans(request.headers["Authorization"])

/** Jeton exigé pour toute écriture : un compte connu du serveur (donc non
 *  révoqué) ou le jeton de modération. Répond 401 et renvoie null sinon. */
private suspend fun io.ktor.server.routing.RoutingCall.jetonÉcriture(
    stockage: Stockage,
    jetonAdmin: String?,
): String? {
    val jeton = jeton() ?: run {
        respond(HttpStatusCode.Unauthorized, "Jeton requis")
        return null
    }
    if (!jeton.estAdmin(jetonAdmin) && !stockage.compteExiste(jeton)) {
        respond(HttpStatusCode.Unauthorized, "Jeton inconnu ou révoqué")
        return null
    }
    return jeton
}

/** Reçoit le corps JSON d'une écriture. Au-delà de [TAILLE_CORPS_MAXIMALE]
 *  octets, répond 413 et renvoie null : l'appelant abandonne alors la route.
 *  Un corps déclaré (Content-Length) est refusé avant lecture ; un corps sans
 *  longueur déclarée (« chunked ») est lu à la laisse, jamais plus. */
private suspend inline fun <reified T : Any> io.ktor.server.routing.RoutingCall.recevoirÉcriture(): T? {
    val déclarée = request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (déclarée != null) {
        if (déclarée > TAILLE_CORPS_MAXIMALE) {
            respond(HttpStatusCode.PayloadTooLarge, "corps limité à 10 Ko")
            return null
        }
        return receive<T>()
    }
    val lu = receiveChannel().readRemaining(TAILLE_CORPS_MAXIMALE + 1L).readByteArray()
    if (lu.size > TAILLE_CORPS_MAXIMALE) {
        respond(HttpStatusCode.PayloadTooLarge, "corps limité à 10 Ko")
        return null
    }
    return try {
        Json.decodeFromString<T>(lu.decodeToString())
    } catch (e: SerializationException) {
        respond(HttpStatusCode.BadRequest, "corps JSON invalide")
        null
    }
}

/** Lit le corps brut d'une requête, borné à [maximum] octets.
 *  Au-delà, répond 413 et renvoie null : l'appelant abandonne alors la route.
 *  Le corps n'est pas journalisé. */
private suspend fun io.ktor.server.routing.RoutingCall.lireCorpsBrut(
    maximum: Int = TAILLE_CORPS_MAXIMALE,
): ByteArray? {
    val libellé = "corps limité à ${maximum / 1024} Ko"
    val déclarée = request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (déclarée != null && déclarée > maximum) {
        respond(HttpStatusCode.PayloadTooLarge, libellé)
        return null
    }
    val lu = receiveChannel().readRemaining(maximum + 1L).readByteArray()
    if (lu.size > maximum) {
        respond(HttpStatusCode.PayloadTooLarge, libellé)
        return null
    }
    return lu
}

/** True si le jeton est celui de la modération (« GWS_ADMIN_TOKEN »). */
private fun String.estAdmin(jetonAdmin: String?) = !jetonAdmin.isNullOrBlank() && this == jetonAdmin

/** Un contenu ne peut être supprimé que par son auteur ou par la modération. */
private fun peutSupprimer(auteur: String, jeton: String, jetonAdmin: String?) =
    auteur == jeton || jeton.estAdmin(jetonAdmin)

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    // Base SQLite : GWS_DATA nomme le fichier `.db` (ou l'ancien `.json`, que
    // la première ouverture importe dans la base voisine, puis archive).
    val stockage = Stockage(File(System.getenv("GWS_DATA") ?: "data/communaute.db"))
    stockage.charger()
    embeddedServer(Netty, port = port) { module(stockage) }.start(wait = true)
}
