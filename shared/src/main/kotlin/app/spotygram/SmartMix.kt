package app.spotygram

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

enum class SmartIntent {
    CALM,
    ENERGETIC,
    HAPPY,
    SAD,
    ROMANTIC,
    AGGRESSIVE,
    FOCUS,
    PARTY,
    WORKOUT,
    SLEEP,
    DRIVE,
    RAINY,
    NIGHT,
    MORNING,
}

data class SmartQuery(
    val years: Set<Int> = emptySet(),
    val decades: Set<Int> = emptySet(),
    val genres: List<String> = emptyList(),
    val excludedGenres: Set<String> = emptySet(),
    val keywords: List<String> = emptyList(),
    val excludedKeywords: Set<String> = emptySet(),
    val intents: Set<SmartIntent> = emptySet(),
    val excludedIntents: Set<SmartIntent> = emptySet(),
    val durationMinSec: Int? = null,
    val durationMaxSec: Int? = null,
    val offlineOnly: Boolean = false,
    val likedOnly: Boolean = false,
    val excludedYears: Set<Int> = emptySet(),
    val excludedDecades: Set<Int> = emptySet(),
)

enum class SmartMixFallback {
    NONE,
    RELAXED_KEYWORDS,
    NO_MATCH,
    RELAXED_FILTERS,
}

data class SmartMixOptions(
    val hideDuplicates: Boolean = true,
    val limit: Int = 100,
    val mixLimit: Int = 50,
    val maxPerArtist: Int = 3,
)

data class SmartMixResult(
    val tracks: List<Track>,
    val mixTracks: List<Track>,
    val parsed: SmartQuery,
    val fallback: SmartMixFallback,
    val relaxed: Boolean,
)

data class MoodProfile(
    val genres: List<String>,
    val energy: Double?,
    val intents: Set<SmartIntent>,
    val decades: Set<Int>,
    val seedIds: Set<String>,
)

data class MoodContinuationOptions(
    val limit: Int = 20,
    val maxPerArtist: Int = 2,
    val hideDuplicates: Boolean = true,
)

data class MoodContinuationResult(
    val tracks: List<Track>,
    val profile: MoodProfile,
    val exhausted: Boolean,
)

private const val SMART_MAX_INPUT_CHARS = 4096
private const val SMART_MAX_NORMALIZED_CHARS = 4096
private const val SMART_MAX_TOKEN_CHARS = 64
private const val SMART_MAX_TOKENS = 256
private const val SMART_MIN_DURATION_SEC = 1
private const val SMART_MAX_DURATION_SEC = 100_000
private const val SMART_SHORT_DURATION_SEC = 180
private const val SMART_LONG_DURATION_SEC = 360
private const val SMART_MAX_DURATION_MINUTES = 1_000_000_000L

fun normalizeSmartText(raw: String): String {
    if (raw.isEmpty()) return ""
    val capped = if (raw.length > SMART_MAX_INPUT_CHARS) {
        var end = SMART_MAX_INPUT_CHARS
        if (end > 0 && Character.isHighSurrogate(raw[end - 1])) end -= 1
        raw.substring(0, end)
    } else {
        raw
    }
    val decomposed = Normalizer.normalize(capped, Normalizer.Form.NFD).lowercase(Locale.ROOT)
    val out = StringBuilder(minOf(decomposed.length, SMART_MAX_NORMALIZED_CHARS))
    var pendingSpace = false
    var index = 0
    while (index < decomposed.length && out.length < SMART_MAX_NORMALIZED_CHARS) {
        val codePoint = decomposed.codePointAt(index)
        index += Character.charCount(codePoint)
        if (isCombiningMark(codePoint)) continue
        if (Character.isLetterOrDigit(codePoint)) {
            if (pendingSpace && out.isNotEmpty()) out.append(' ')
            pendingSpace = false
            out.appendCodePoint(codePoint)
        } else {
            pendingSpace = true
        }
    }
    return out.toString()
}

private fun isCombiningMark(codePoint: Int): Boolean =
    when (Character.getType(codePoint)) {
        Character.NON_SPACING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
        -> true
        else -> false
    }

internal fun smartTokens(raw: String): List<String> {
    val normalized = normalizeSmartText(raw)
    if (normalized.isEmpty()) return emptyList()
    val tokens = ArrayList<String>()
    for (rawToken in normalized.split(' ')) {
        if (rawToken.isEmpty()) continue
        val token = if (rawToken.length > SMART_MAX_TOKEN_CHARS) {
            rawToken.substring(0, SMART_MAX_TOKEN_CHARS)
        } else {
            rawToken
        }
        tokens.add(token)
        if (tokens.size >= SMART_MAX_TOKENS) break
    }
    return tokens
}

private val smartGenreAliases: Map<String, String> =
    mapOf(
        "rock" to "rock",
        "pop" to "pop",
        "jazz" to "jazz",
        "bebop" to "jazz",
        "blues" to "blues",
        "soul" to "soul",
        "motown" to "soul",
        "rnb" to "rnb",
        "funk" to "funk",
        "disco" to "disco",
        "discoteca" to "disco",
        "discotecas" to "disco",
        "italodisco" to "disco",
        "dance" to "dance",
        "danca" to "dance",
        "eurodance" to "dance",
        "electronic" to "electronic",
        "electronica" to "electronic",
        "eletronica" to "electronic",
        "eletronico" to "electronic",
        "edm" to "electronic",
        "electro" to "electronic",
        "synthwave" to "electronic",
        "retrowave" to "electronic",
        "vaporwave" to "electronic",
        "outrun" to "electronic",
        "darkwave" to "electronic",
        "industrial" to "electronic",
        "chiptune" to "electronic",
        "house" to "house",
        "techno" to "techno",
        "trance" to "trance",
        "psytrance" to "trance",
        "hardstyle" to "electronic",
        "dubstep" to "electronic",
        "dnb" to "electronic",
        "jungle" to "electronic",
        "breakbeat" to "electronic",
        "idm" to "electronic",
        "ambient" to "ambient",
        "ambiental" to "ambient",
        "chillout" to "ambient",
        "newage" to "ambient",
        "lofi" to "lofi",
        "chillhop" to "lofi",
        "hiphop" to "hip-hop",
        "rap" to "hip-hop",
        "trap" to "hip-hop",
        "drill" to "hip-hop",
        "grime" to "hip-hop",
        "reggae" to "reggae",
        "dub" to "reggae",
        "ska" to "reggae",
        "dancehall" to "reggae",
        "reggaeton" to "reggaeton",
        "latin" to "latin",
        "latino" to "latin",
        "latina" to "latin",
        "salsa" to "latin",
        "bachata" to "latin",
        "merengue" to "latin",
        "cumbia" to "latin",
        "tango" to "latin",
        "world" to "world",
        "etnica" to "world",
        "etnico" to "world",
        "ethnic" to "world",
        "afrobeat" to "world",
        "afrobeats" to "world",
        "amapiano" to "world",
        "kuduro" to "world",
        "classical" to "classical",
        "classica" to "classical",
        "classico" to "classical",
        "orchestral" to "classical",
        "orquestral" to "classical",
        "baroque" to "classical",
        "barroco" to "classical",
        "opera" to "classical",
        "instrumental" to "instrumental",
        "instrumentais" to "instrumental",
        "folk" to "folk",
        "acoustic" to "folk",
        "acustico" to "folk",
        "acustica" to "folk",
        "country" to "country",
        "americana" to "country",
        "punk" to "punk",
        "hardcore" to "punk",
        "metal" to "metal",
        "metalcore" to "metal",
        "deathcore" to "metal",
        "heavymetal" to "metal",
        "indie" to "indie",
        "alternative" to "alternative",
        "alternativo" to "alternative",
        "alternativa" to "alternative",
        "grunge" to "alternative",
        "shoegaze" to "alternative",
        "britpop" to "alternative",
        "emo" to "alternative",
        "rockabilly" to "rock",
        "hardrock" to "rock",
        "poprock" to "rock",
        "soundtrack" to "soundtrack",
        "trilha" to "soundtrack",
        "trilhas" to "soundtrack",
        "ost" to "soundtrack",
        "fado" to "fado",
        "samba" to "samba",
        "mpb" to "mpb",
        "tropicalia" to "mpb",
        "tropicalismo" to "mpb",
        "bossa" to "bossa nova",
        "kizomba" to "kizomba",
        "semba" to "kizomba",
        "zouk" to "kizomba",
        "sertanejo" to "sertanejo",
        "sertaneja" to "sertanejo",
        "pagode" to "pagode",
        "axe" to "axe",
        "forro" to "forro",
        "baiao" to "forro",
        "piseiro" to "forro",
        "gospel" to "gospel",
        "cristao" to "gospel",
        "crista" to "gospel",
        "christian" to "gospel",
        "worship" to "gospel",
        "kpop" to "k-pop",
        "jpop" to "j-pop",
        "anime" to "anime",
        "synthpop" to "pop",
        "electropop" to "pop",
    )

private val smartGenrePhrases: List<Pair<List<String>, String>> =
    listOf(
        listOf("bossa", "nova") to "bossa nova",
        listOf("hip", "hop") to "hip-hop",
        listOf("lo", "fi") to "lofi",
        listOf("r", "b") to "rnb",
        listOf("r", "and", "b") to "rnb",
        listOf("rhythm", "and", "blues") to "rnb",
        listOf("trilha", "sonora") to "soundtrack",
        listOf("banda", "sonora") to "soundtrack",
        listOf("trilha", "de", "filme") to "soundtrack",
        listOf("movie", "soundtrack") to "soundtrack",
        listOf("film", "soundtrack") to "soundtrack",
        listOf("game", "music") to "soundtrack",
        listOf("video", "game", "music") to "soundtrack",
        listOf("rock", "and", "roll") to "rock",
        listOf("rock", "n", "roll") to "rock",
        listOf("rock", "roll") to "rock",
        listOf("pop", "rock") to "rock",
        listOf("hard", "rock") to "rock",
        listOf("soft", "rock") to "rock",
        listOf("classic", "rock") to "rock",
        listOf("prog", "rock") to "rock",
        listOf("progressive", "rock") to "rock",
        listOf("psychedelic", "rock") to "rock",
        listOf("rock", "psicodelico") to "rock",
        listOf("garage", "rock") to "rock",
        listOf("j", "rock") to "rock",
        listOf("heavy", "metal") to "metal",
        listOf("metal", "pesado") to "metal",
        listOf("death", "metal") to "metal",
        listOf("black", "metal") to "metal",
        listOf("thrash", "metal") to "metal",
        listOf("power", "metal") to "metal",
        listOf("doom", "metal") to "metal",
        listOf("nu", "metal") to "metal",
        listOf("symphonic", "metal") to "metal",
        listOf("punk", "rock") to "punk",
        listOf("pop", "punk") to "punk",
        listOf("hardcore", "punk") to "punk",
        listOf("post", "punk") to "punk",
        listOf("alternative", "rock") to "alternative",
        listOf("alt", "rock") to "alternative",
        listOf("rock", "alternativo") to "alternative",
        listOf("indie", "rock") to "indie",
        listOf("indie", "pop") to "indie",
        listOf("indie", "folk") to "indie",
        listOf("smooth", "jazz") to "jazz",
        listOf("jazz", "fusion") to "jazz",
        listOf("blues", "rock") to "blues",
        listOf("neo", "soul") to "soul",
        listOf("funk", "carioca") to "funk",
        listOf("funk", "brasileiro") to "funk",
        listOf("brazilian", "funk") to "funk",
        listOf("old", "school", "funk") to "funk",
        listOf("deep", "house") to "house",
        listOf("tech", "house") to "house",
        listOf("acid", "house") to "house",
        listOf("progressive", "house") to "house",
        listOf("hard", "techno") to "techno",
        listOf("minimal", "techno") to "techno",
        listOf("psy", "trance") to "trance",
        listOf("progressive", "trance") to "trance",
        listOf("drum", "and", "bass") to "electronic",
        listOf("drum", "bass") to "electronic",
        listOf("drum", "n", "bass") to "electronic",
        listOf("future", "bass") to "electronic",
        listOf("electronic", "dance", "music") to "electronic",
        listOf("lo", "fi", "hip", "hop") to "lofi",
        listOf("lofi", "hip", "hop") to "lofi",
        listOf("lo", "fi", "beats") to "lofi",
        listOf("lofi", "beats") to "lofi",
        listOf("chill", "hop") to "lofi",
        listOf("chill", "beats") to "lofi",
        listOf("boom", "bap") to "hip-hop",
        listOf("samba", "enredo") to "samba",
        listOf("pagode", "baiano") to "pagode",
        listOf("sertanejo", "universitario") to "sertanejo",
        listOf("sertanejo", "raiz") to "sertanejo",
        listOf("musica", "popular", "brasileira") to "mpb",
        listOf("classical", "music") to "classical",
        listOf("musica", "classica") to "classical",
        listOf("chamber", "music") to "classical",
        listOf("folk", "rock") to "folk",
        listOf("country", "rock") to "country",
        listOf("country", "music") to "country",
        listOf("musica", "country") to "country",
        listOf("new", "age") to "ambient",
        listOf("nova", "era") to "ambient",
        listOf("nu", "disco") to "disco",
        listOf("italo", "disco") to "disco",
        listOf("dance", "pop") to "dance",
        listOf("euro", "dance") to "dance",
        listOf("synth", "pop") to "pop",
        listOf("dream", "pop") to "pop",
        listOf("k", "pop") to "k-pop",
        listOf("j", "pop") to "j-pop",
        listOf("anime", "ost") to "anime",
        listOf("latin", "pop") to "latin",
        listOf("world", "music") to "world",
        listOf("musica", "do", "mundo") to "world",
    )

fun normalizeSmartGenre(value: String): String {
    val normalized = normalizeSmartText(normalizeGenreToken(value))
    if (normalized.isEmpty()) return ""
    smartGenrePhrases.firstOrNull { (phrase, _) -> phrase.joinToString(" ") == normalized }
        ?.let { return it.second }
    return smartGenreAliases[normalized] ?: normalized
}

internal fun smartGenreTokens(genre: String): List<String> =
    genreTokens(genre).map { normalizeSmartGenre(it) }.filter { it.isNotEmpty() }.distinct()

private val smartIntentAliases: Map<String, SmartIntent> =
    buildMap {
        fun putAll(intent: SmartIntent, vararg words: String) {
            for (word in words) put(word, intent)
        }
        putAll(
            SmartIntent.CALM,
            "calm", "calmo", "calma", "calmos", "calmas", "relaxar", "relaxa", "relaxante",
            "relaxado", "relaxada", "relax", "relaxing", "relaxed", "chill",
            "suave", "suaves", "leve", "leves", "tranquilo", "tranquila", "tranquilos",
            "tranquilas", "peaceful", "inverno", "winter", "campo", "countryside", "casa", "home",
            "cozinha", "jantar", "cooking", "cozinhar", "yoga", "meditacao", "neve", "snow",
            "frio", "cold",
        )
        putAll(
            SmartIntent.ENERGETIC,
            "energetic", "energetico", "energetica", "energeticos", "energeticas", "fast",
            "agitado", "agitada", "agitados", "agitadas", "energico", "energetica",
        )
        putAll(
            SmartIntent.HAPPY,
            "happy", "feliz", "felizes", "animado", "animada", "animados", "animadas",
            "alegre", "alegres", "verao", "summer", "primavera", "spring", "praia", "beach",
            "mar", "sol", "sun", "calor", "hot", "friends", "amigos", "familia", "family",
            "natal", "christmas",
        )
        putAll(
            SmartIntent.SAD,
            "sad", "triste", "tristes", "melancolia", "melancolico", "melancolica",
            "melancolicos", "melancolicas", "sadness", "melancholy", "deprimido", "deprimida",
            "saudade", "saudades", "tristeza", "outono", "autumn",
        )
        putAll(
            SmartIntent.ROMANTIC,
            "romantic", "romantico", "romantica", "romanticos", "romanticas", "romance",
            "romances", "amor", "love", "apaixonado", "apaixonada", "namorar", "coracao",
        )
        putAll(
            SmartIntent.AGGRESSIVE,
            "aggressive", "agressivo", "agressiva", "agressivos", "agressivas", "pesado",
            "pesada", "pesados", "pesadas", "raiva", "angry", "anger", "agressividade",
        )
        putAll(
            SmartIntent.FOCUS,
            "focus", "foco", "focar", "estudar", "estudo", "estudos", "studying", "study",
            "concentracao", "concentrar", "concentrado", "concentrada", "leitura", "reading",
            "ler", "read", "programar", "coding", "code", "escrever", "writing", "work",
            "trabalho", "escritorio", "office", "working",
        )
        putAll(
            SmartIntent.PARTY,
            "party", "parties", "festa", "festas", "balada", "baladas", "club", "clubs",
            "clube", "dancar", "dancing", "upbeat",
        )
        putAll(
            SmartIntent.WORKOUT,
            "workout", "workouts", "treinar", "treino", "treinos", "academia", "academias",
            "ginasio", "ginasios", "corrida", "corridas", "correr", "running", "run", "gym",
            "fitness", "training", "caminhada", "caminhadas", "walking",
        )
        putAll(
            SmartIntent.SLEEP,
            "sleep", "sleeping", "sleepy", "dormir", "dorme", "sono", "sonolento", "sonolenta",
            "bedtime", "descansar", "descanso",
        )
        putAll(
            SmartIntent.DRIVE,
            "drive", "driving", "viagem", "viagens", "viajar", "viajando", "estrada", "estradas",
            "roadtrip", "road", "estrada", "carro", "carros", "car", "conduzir", "cidade", "city",
        )
        putAll(
            SmartIntent.RAINY,
            "rainy", "rain", "raining", "chuva", "chuvas", "chuvoso", "chuvosa", "trovoada",
            "trovoadas", "storm", "stormy",
        )
        putAll(
            SmartIntent.NIGHT,
            "night", "nights", "noite", "noites", "noturno", "noturna", "noturnos", "noturnas",
            "sunset", "entardecer", "afterwork", "fimdetarde",
        )
        putAll(
            SmartIntent.MORNING,
            "morning", "mornings", "manha", "manhas", "amanhecer", "cafe", "acordar", "sunrise",
            "breakfast",
        )
    }

private val smartIntentPhrases: List<Pair<List<String>, SmartIntent?>> =
    listOf(
        listOf("road", "trip") to SmartIntent.DRIVE,
        listOf("work", "out") to SmartIntent.WORKOUT,
        listOf("working", "out") to SmartIntent.WORKOUT,
        listOf("to", "dance") to SmartIntent.PARTY,
        listOf("para", "dance") to SmartIntent.PARTY,
        listOf("para", "dancar") to SmartIntent.PARTY,
        listOf("let", "s", "dance") to SmartIntent.PARTY,
        listOf("lets", "dance") to SmartIntent.PARTY,
        listOf("up", "beat") to SmartIntent.PARTY,
        listOf("high", "energy") to SmartIntent.ENERGETIC,
        listOf("alta", "energia") to SmartIntent.ENERGETIC,
        listOf("energia", "alta") to SmartIntent.ENERGETIC,
        listOf("low", "energy") to SmartIntent.CALM,
        listOf("baixa", "energia") to SmartIntent.CALM,
        listOf("energia", "baixa") to SmartIntent.CALM,
        listOf("medium", "energy") to null,
        listOf("mid", "energy") to null,
        listOf("media", "energia") to null,
        listOf("energia", "media") to null,
        listOf("good", "morning") to SmartIntent.MORNING,
        listOf("good", "night") to SmartIntent.NIGHT,
        listOf("after", "work") to SmartIntent.NIGHT,
        listOf("fim", "do", "dia") to SmartIntent.NIGHT,
        listOf("fim", "de", "tarde") to SmartIntent.NIGHT,
        listOf("end", "of", "day") to SmartIntent.NIGHT,
        listOf("end", "of", "the", "day") to SmartIntent.NIGHT,
        listOf("por", "do", "sol") to SmartIntent.NIGHT,
        listOf("nascer", "do", "sol") to SmartIntent.MORNING,
        listOf("cafe", "da", "manha") to SmartIntent.MORNING,
    )

private val smartEnergyAliases: Map<String, SmartIntent?> =
    mapOf(
        "high" to SmartIntent.ENERGETIC,
        "low" to SmartIntent.CALM,
        "medium" to null,
        "medio" to null,
        "media" to null,
        "energia" to null,
    )

private val smartOfflineTokens: Set<String> =
    setOf(
        "offline", "descarregadas", "descarregada", "descarregados", "descarregado",
        "downloaded",
    )

private val smartOfflinePhrases: List<List<String>> =
    listOf(
        listOf("on", "device"),
        listOf("no", "dispositivo"),
    )

private data class SmartPhraseRule(
    val type: SmartMatchType,
    val tokens: List<String>,
    val text: String = "",
    val intent: SmartIntent? = null,
)

private val smartPhraseRules: List<SmartPhraseRule> =
    buildList {
        for (phrase in smartOfflinePhrases) {
            add(SmartPhraseRule(SmartMatchType.OFFLINE, phrase))
        }
        for ((phrase, canonical) in smartGenrePhrases) {
            add(SmartPhraseRule(SmartMatchType.GENRE, phrase, text = canonical))
        }
        for ((phrase, intent) in smartIntentPhrases) {
            add(SmartPhraseRule(SmartMatchType.INTENT, phrase, intent = intent))
        }
    }.sortedByDescending { it.tokens.size }

private val smartLikedTokens: Set<String> =
    setOf(
        "favoritas", "favorita", "favoritos", "favorito", "favorites", "favorite", "liked",
        "likes", "curtidas", "curtida", "curtidos", "curtido",
    )

private val smartNegations: Set<String> =
    setOf(
        "sem", "nao", "nem", "excepto", "exceto", "tirando", "without", "not", "except",
        "excluding",
    )

private val smartNegationContinuations: Set<String> =
    setOf("e", "ou", "and", "or", "nor")

private val smartStopwords: Set<String> =
    setOf(
        "para", "pra", "pro", "por", "pelo", "pela", "pelos", "pelas", "de", "do", "da", "dos",
        "das", "dum", "duma", "com", "co", "que", "quem", "qual", "quais", "um", "uma", "uns",
        "umas", "o", "a", "os", "as", "ao", "aos", "e", "eh", "ou", "em", "no", "na", "nas", "num",
        "numa", "se", "me", "te", "nos", "vos", "eu", "tu", "ele", "ela", "eles", "elas", "meu",
        "minha", "meus", "minhas", "teu", "tua", "seu", "sua", "seus", "suas", "isso", "isto",
        "aquilo", "este", "esta", "esse", "essa", "estes", "estas", "esses", "essas", "aqui",
        "ali", "la", "ja", "so", "muito", "muita", "muitos", "muitas", "pouco", "algo", "algum",
        "alguma", "alguns", "algumas", "tipo", "como", "for", "to", "with", "the", "and", "or",
        "in", "on", "at", "of", "from", "by", "my", "i", "we", "you", "your", "some", "any",
        "an", "is", "are", "be", "it", "this", "that", "these", "those", "please", "favor",
        "want", "wanna", "need", "looking", "look", "listen", "listening", "let", "lets", "s",
        "like", "something", "anything", "good", "boa", "bom", "music", "musics", "musica",
        "musicas", "song", "songs", "mix", "mixes", "play", "playing", "playlist", "playlists",
        "track", "tracks", "faixa", "faixas", "album", "albums", "ouvir", "escutar", "escuta",
        "tocar", "toca", "toque", "quero", "queria", "gostaria", "preciso", "vamos", "vai",
        "vou", "cria", "criar", "faz", "fazer", "monta", "montar", "gere", "gerar",
        "seleciona", "selecionar", "busca", "buscar", "procura", "procurar", "procure",
        "encontra", "encontrar", "can", "could", "would",
    )

private enum class SmartMatchType {
    STOP,
    GENRE,
    INTENT,
    DECADE,
    YEAR,
    DURATION_MIN,
    DURATION_MAX,
    OFFLINE,
    LIKED,
}

private data class SmartMatch(
    val type: SmartMatchType,
    val length: Int = 1,
    val value: Int = 0,
    val text: String = "",
    val intent: SmartIntent? = null,
)

private val smartDecadeMarkers: Set<String> =
    setOf("anos", "ano", "decada", "decadas", "decade", "decades", "years", "year")

private val smartDecadeConnectors: Set<String> =
    setOf("de", "do", "da", "dos", "das", "of")

private val smartDecadeWords: Map<String, Int> =
    buildMap {
        fun add(start: Int, vararg words: String) {
            for (word in words) put(word, start)
        }
        add(2020, "vinte", "twenties")
        add(1930, "trinta", "thirties")
        add(1940, "quarenta", "forties")
        add(1950, "cinquenta", "fifties")
        add(1960, "sessenta", "sixties")
        add(1970, "setenta", "seventies")
        add(1980, "oitenta", "eighties")
        add(1990, "noventa", "nineties")
    }

private val smartShortTokens: Set<String> =
    setOf("curto", "curta", "curtos", "curtas", "short")

private val smartLongTokens: Set<String> =
    setOf("longo", "longa", "longos", "longas", "long")

private val smartMaxComparators: Set<String> =
    setOf("menos", "ate", "under", "below", "max", "maximo", "maximum", "less", "up")

private val smartMinComparators: Set<String> =
    setOf("mais", "over", "above", "acima", "more", "min", "minimo", "minimum", "least")

private val smartDurationConnectors: Set<String> =
    setOf("de", "do", "da", "que", "than", "to", "of")

private val smartDurationUnits: Set<String> =
    setOf("min", "mins", "minuto", "minutos", "minute", "minutes", "m")

private val smartNumberWords: Map<String, Long> =
    mapOf(
        "zero" to 0,
        "um" to 1,
        "uma" to 1,
        "one" to 1,
        "dois" to 2,
        "duas" to 2,
        "two" to 2,
        "tres" to 3,
        "three" to 3,
        "quatro" to 4,
        "four" to 4,
        "cinco" to 5,
        "five" to 5,
        "seis" to 6,
        "six" to 6,
        "sete" to 7,
        "seven" to 7,
        "oito" to 8,
        "eight" to 8,
        "nove" to 9,
        "nine" to 9,
        "dez" to 10,
        "ten" to 10,
        "quinze" to 15,
        "fifteen" to 15,
        "vinte" to 20,
        "twenty" to 20,
        "trinta" to 30,
        "thirty" to 30,
        "quarenta" to 40,
        "forty" to 40,
        "cinquenta" to 50,
        "fifty" to 50,
        "sessenta" to 60,
        "sixty" to 60,
    )

private fun matchesSmartPhrase(tokens: List<String>, index: Int, phrase: List<String>): Boolean {
    if (index + phrase.size > tokens.size) return false
    for (offset in phrase.indices) {
        if (tokens[index + offset] != phrase[offset]) return false
    }
    return true
}

private fun smartDecadeStartFromTwoDigit(value: Int): Int {
    val twoDigit = (value / 10) * 10
    return if (twoDigit <= 20) 2000 + twoDigit else 1900 + twoDigit
}

private fun parseSmartDecadeSuffix(token: String): Int? {
    if (token.length < 3 || !token.endsWith("s")) return null
    val digits = token.substring(0, token.length - 1)
    if (!digits.all { it in '0'..'9' }) return null
    return when (digits.length) {
        2 -> {
            val value = digits.toIntOrNull() ?: return null
            smartDecadeStartFromTwoDigit(value)
        }
        4 -> {
            val value = digits.toIntOrNull() ?: return null
            if (value in 1900..2100) (value / 10) * 10 else null
        }
        else -> null
    }
}

private fun parseSmartDecadeNumber(token: String, allowTwoDigit: Boolean): Int? {
    if (token.isEmpty() || !token.all { it in '0'..'9' }) return null
    if (token.length == 2 && allowTwoDigit) {
        val value = token.toIntOrNull() ?: return null
        return smartDecadeStartFromTwoDigit(value)
    }
    if (token.length == 4) {
        val value = token.toIntOrNull() ?: return null
        if (value in 1900..2100) return (value / 10) * 10
    }
    return null
}

private fun parseSmartDecadeValue(token: String, allowTwoDigit: Boolean): Int? =
    parseSmartDecadeSuffix(token) ?: smartDecadeWords[token] ?: parseSmartDecadeNumber(token, allowTwoDigit)

private fun parseSmartYear(token: String): Int? {
    if (token.length != 4 || !token.all { it in '0'..'9' }) return null
    val year = token.toIntOrNull() ?: return null
    return year.takeIf { it in 1900..2100 }
}

private fun matchSmartDecade(tokens: List<String>, index: Int): SmartMatch? {
    val token = tokens[index]
    if (token in smartDecadeMarkers) {
        var cursor = index + 1
        if (cursor < tokens.size && tokens[cursor] in smartDecadeConnectors) cursor += 1
        if (
            cursor < tokens.size &&
            tokens[cursor] in smartDecadeMarkers &&
            token in setOf("decada", "decadas", "decade", "decades")
        ) {
            cursor += 1
            if (cursor < tokens.size && tokens[cursor] in smartDecadeConnectors) cursor += 1
        }
        if (cursor >= tokens.size) return SmartMatch(SmartMatchType.STOP, 1)
        val candidate = tokens[cursor]
        val singular = token == "ano" || token == "year"
        if (singular) {
            val year = parseSmartYear(candidate)
            if (year != null) return SmartMatch(SmartMatchType.YEAR, cursor - index + 1, year)
        }
        val decade = parseSmartDecadeValue(candidate, allowTwoDigit = true)
            ?: return SmartMatch(SmartMatchType.STOP, 1)
        return SmartMatch(SmartMatchType.DECADE, cursor - index + 1, decade)
    }
    val decade = parseSmartDecadeSuffix(token) ?: smartDecadeWords[token] ?: return null
    return SmartMatch(SmartMatchType.DECADE, 1, decade)
}

private fun parseSmartDecimalMinutes(token: String): Long? {
    if (token.isEmpty() || !token.all { it in '0'..'9' }) return null
    var value = 0L
    for (char in token) {
        if (value >= SMART_MAX_DURATION_MINUTES) return SMART_MAX_DURATION_MINUTES
        val digit = char - '0'
        value = if (value > (SMART_MAX_DURATION_MINUTES - digit) / 10) {
            SMART_MAX_DURATION_MINUTES
        } else {
            value * 10 + digit
        }
    }
    return value
}

private fun parseSmartMergedDuration(token: String): Long? {
    var split = 0
    while (split < token.length && token[split] in '0'..'9') split += 1
    if (split == 0 || split >= token.length) return null
    if (token.substring(split) !in smartDurationUnits) return null
    return parseSmartDecimalMinutes(token.substring(0, split))
}

private fun parseSmartDurationAmount(tokens: List<String>, index: Int): Pair<Long, Int>? {
    if (index >= tokens.size) return null
    val token = tokens[index]
    val merged = parseSmartMergedDuration(token)
    if (merged != null) return merged to 1
    val number = parseSmartDecimalMinutes(token) ?: smartNumberWords[token] ?: return null
    if (index + 1 >= tokens.size || tokens[index + 1] !in smartDurationUnits) return null
    return number to 2
}

private fun clampSmartDurationSeconds(minutes: Long): Int {
    val seconds = minutes.coerceAtMost(SMART_MAX_DURATION_MINUTES) * 60L
    return seconds.coerceIn(SMART_MIN_DURATION_SEC.toLong(), SMART_MAX_DURATION_SEC.toLong()).toInt()
}

private fun matchSmartDuration(tokens: List<String>, index: Int): SmartMatch? {
    val token = tokens[index]
    var maxMode: Boolean? = null
    var comparatorLength = 1
    when {
        token in smartMaxComparators -> maxMode = true
        token in smartMinComparators -> maxMode = false
        token == "at" && index + 1 < tokens.size && tokens[index + 1] == "least" -> {
            maxMode = false
            comparatorLength = 2
        }
        token == "pelo" && index + 1 < tokens.size && tokens[index + 1] == "menos" -> {
            maxMode = true
            comparatorLength = 2
        }
    }
    val isMax = maxMode ?: return null
    var cursor = index + comparatorLength
    if (cursor < tokens.size && tokens[cursor] in smartDurationConnectors) cursor += 1
    val amount = parseSmartDurationAmount(tokens, cursor) ?: return null
    val seconds = clampSmartDurationSeconds(amount.first)
    val length = cursor + amount.second - index
    return SmartMatch(
        type = if (isMax) SmartMatchType.DURATION_MAX else SmartMatchType.DURATION_MIN,
        length = length,
        value = seconds,
    )
}

private fun matchSmartSingle(tokens: List<String>, index: Int): SmartMatch? {
    val token = tokens[index]
    if (token in smartOfflineTokens) return SmartMatch(SmartMatchType.OFFLINE, 1)
    if (token in smartLikedTokens) return SmartMatch(SmartMatchType.LIKED, 1)
    if (token in smartShortTokens) {
        return SmartMatch(SmartMatchType.DURATION_MAX, 1, SMART_SHORT_DURATION_SEC)
    }
    if (token in smartLongTokens) {
        return SmartMatch(SmartMatchType.DURATION_MIN, 1, SMART_LONG_DURATION_SEC)
    }
    parseSmartDecadeSuffix(token)?.let { return SmartMatch(SmartMatchType.DECADE, 1, it) }
    smartDecadeWords[token]?.let { return SmartMatch(SmartMatchType.DECADE, 1, it) }
    parseSmartYear(token)?.let { return SmartMatch(SmartMatchType.YEAR, 1, it) }
    smartGenreAliases[token]?.let { return SmartMatch(SmartMatchType.GENRE, 1, text = it) }
    smartIntentAliases[token]?.let {
        return SmartMatch(SmartMatchType.INTENT, 1, intent = it)
    }
    if (smartEnergyAliases.containsKey(token)) {
        return SmartMatch(SmartMatchType.INTENT, 1, intent = smartEnergyAliases[token])
    }
    if (token in smartNegations) return null
    if (token in smartStopwords) return SmartMatch(SmartMatchType.STOP, 1)
    return null
}

private fun matchSmartAt(tokens: List<String>, index: Int): SmartMatch? {
    for (rule in smartPhraseRules) {
        if (matchesSmartPhrase(tokens, index, rule.tokens)) {
            return SmartMatch(
                type = rule.type,
                length = rule.tokens.size,
                text = rule.text,
                intent = rule.intent,
            )
        }
    }
    matchSmartDuration(tokens, index)?.let { return it }
    matchSmartDecade(tokens, index)?.let { return it }
    return matchSmartSingle(tokens, index)
}

internal fun smartIntentEnergy(intent: SmartIntent): Int =
    when (intent) {
        SmartIntent.ENERGETIC, SmartIntent.PARTY, SmartIntent.WORKOUT, SmartIntent.AGGRESSIVE -> 3
        SmartIntent.HAPPY, SmartIntent.DRIVE -> 2
        SmartIntent.CALM, SmartIntent.ROMANTIC, SmartIntent.FOCUS, SmartIntent.RAINY, SmartIntent.NIGHT,
        SmartIntent.MORNING,
        -> 1
        SmartIntent.SAD, SmartIntent.SLEEP -> 0
    }

private data class SmartGenreProfile(val energy: Double, val intents: Set<SmartIntent>)

private val smartGenreProfiles: Map<String, SmartGenreProfile> =
    mapOf(
        "ambient" to SmartGenreProfile(0.15, setOf(SmartIntent.CALM, SmartIntent.SLEEP, SmartIntent.FOCUS, SmartIntent.RAINY)),
        "classical" to SmartGenreProfile(0.25, setOf(SmartIntent.CALM, SmartIntent.FOCUS, SmartIntent.SLEEP, SmartIntent.ROMANTIC)),
        "lofi" to SmartGenreProfile(0.25, setOf(SmartIntent.CALM, SmartIntent.FOCUS, SmartIntent.SLEEP, SmartIntent.RAINY, SmartIntent.NIGHT)),
        "jazz" to SmartGenreProfile(0.35, setOf(SmartIntent.CALM, SmartIntent.ROMANTIC, SmartIntent.NIGHT, SmartIntent.FOCUS)),
        "blues" to SmartGenreProfile(0.40, setOf(SmartIntent.SAD, SmartIntent.CALM, SmartIntent.NIGHT)),
        "folk" to SmartGenreProfile(0.35, setOf(SmartIntent.CALM, SmartIntent.SAD, SmartIntent.MORNING, SmartIntent.ROMANTIC)),
        "bossa nova" to SmartGenreProfile(0.30, setOf(SmartIntent.CALM, SmartIntent.ROMANTIC, SmartIntent.MORNING)),
        "fado" to SmartGenreProfile(0.35, setOf(SmartIntent.SAD, SmartIntent.ROMANTIC, SmartIntent.CALM, SmartIntent.NIGHT)),
        "mpb" to SmartGenreProfile(0.40, setOf(SmartIntent.CALM, SmartIntent.ROMANTIC, SmartIntent.HAPPY)),
        "instrumental" to SmartGenreProfile(0.30, setOf(SmartIntent.FOCUS, SmartIntent.CALM, SmartIntent.SLEEP, SmartIntent.MORNING)),
        "soundtrack" to SmartGenreProfile(0.45, setOf(SmartIntent.FOCUS, SmartIntent.CALM, SmartIntent.DRIVE, SmartIntent.ROMANTIC, SmartIntent.RAINY)),
        "indie" to SmartGenreProfile(0.45, setOf(SmartIntent.CALM, SmartIntent.SAD, SmartIntent.MORNING, SmartIntent.ROMANTIC, SmartIntent.NIGHT)),
        "country" to SmartGenreProfile(0.45, setOf(SmartIntent.CALM, SmartIntent.DRIVE, SmartIntent.SAD, SmartIntent.MORNING, SmartIntent.ROMANTIC)),
        "reggae" to SmartGenreProfile(0.50, setOf(SmartIntent.HAPPY, SmartIntent.CALM, SmartIntent.DRIVE, SmartIntent.MORNING)),
        "soul" to SmartGenreProfile(0.50, setOf(SmartIntent.ROMANTIC, SmartIntent.HAPPY, SmartIntent.NIGHT)),
        "rnb" to SmartGenreProfile(0.50, setOf(SmartIntent.ROMANTIC, SmartIntent.NIGHT, SmartIntent.HAPPY)),
        "kizomba" to SmartGenreProfile(0.50, setOf(SmartIntent.ROMANTIC, SmartIntent.PARTY, SmartIntent.NIGHT)),
        "sertanejo" to SmartGenreProfile(0.55, setOf(SmartIntent.HAPPY, SmartIntent.ROMANTIC, SmartIntent.DRIVE)),
        "pop" to SmartGenreProfile(0.65, setOf(SmartIntent.HAPPY, SmartIntent.PARTY, SmartIntent.ROMANTIC, SmartIntent.WORKOUT)),
        "alternative" to SmartGenreProfile(0.65, setOf(SmartIntent.ENERGETIC, SmartIntent.SAD, SmartIntent.NIGHT, SmartIntent.DRIVE)),
        "pagode" to SmartGenreProfile(0.65, setOf(SmartIntent.HAPPY, SmartIntent.PARTY, SmartIntent.ROMANTIC)),
        "hip-hop" to SmartGenreProfile(0.70, setOf(SmartIntent.ENERGETIC, SmartIntent.WORKOUT, SmartIntent.PARTY, SmartIntent.DRIVE)),
        "samba" to SmartGenreProfile(0.70, setOf(SmartIntent.HAPPY, SmartIntent.PARTY, SmartIntent.DRIVE)),
        "rock" to SmartGenreProfile(0.75, setOf(SmartIntent.ENERGETIC, SmartIntent.WORKOUT, SmartIntent.DRIVE)),
        "funk" to SmartGenreProfile(0.75, setOf(SmartIntent.PARTY, SmartIntent.HAPPY, SmartIntent.WORKOUT, SmartIntent.DRIVE)),
        "disco" to SmartGenreProfile(0.75, setOf(SmartIntent.PARTY, SmartIntent.HAPPY, SmartIntent.WORKOUT)),
        "axe" to SmartGenreProfile(0.75, setOf(SmartIntent.PARTY, SmartIntent.HAPPY, SmartIntent.WORKOUT)),
        "electronic" to SmartGenreProfile(0.80, setOf(SmartIntent.PARTY, SmartIntent.WORKOUT, SmartIntent.ENERGETIC, SmartIntent.DRIVE, SmartIntent.NIGHT)),
        "dance" to SmartGenreProfile(0.85, setOf(SmartIntent.PARTY, SmartIntent.WORKOUT, SmartIntent.ENERGETIC, SmartIntent.HAPPY)),
        "house" to SmartGenreProfile(0.85, setOf(SmartIntent.PARTY, SmartIntent.WORKOUT, SmartIntent.ENERGETIC, SmartIntent.DRIVE, SmartIntent.NIGHT)),
        "trance" to SmartGenreProfile(0.85, setOf(SmartIntent.ENERGETIC, SmartIntent.PARTY, SmartIntent.DRIVE, SmartIntent.NIGHT, SmartIntent.FOCUS)),
        "punk" to SmartGenreProfile(0.85, setOf(SmartIntent.ENERGETIC, SmartIntent.AGGRESSIVE, SmartIntent.WORKOUT, SmartIntent.PARTY)),
        "techno" to SmartGenreProfile(0.90, setOf(SmartIntent.PARTY, SmartIntent.WORKOUT, SmartIntent.ENERGETIC, SmartIntent.DRIVE, SmartIntent.NIGHT, SmartIntent.FOCUS)),
        "metal" to SmartGenreProfile(0.95, setOf(SmartIntent.AGGRESSIVE, SmartIntent.ENERGETIC, SmartIntent.WORKOUT)),
    )

private fun smartGenreProfile(genre: String): SmartGenreProfile {
    val tokens = smartGenreTokens(genre)
    if (tokens.isEmpty()) return SmartGenreProfile(0.5, emptySet())
    val known = tokens.mapNotNull { smartGenreProfiles[it] }
    if (known.isEmpty()) return SmartGenreProfile(0.5, emptySet())
    return SmartGenreProfile(
        energy = known.sumOf { it.energy } / known.size,
        intents = linkedSetOf<SmartIntent>().apply { known.forEach { addAll(it.intents) } },
    )
}

private fun smartKnownGenreProfile(genre: String): Pair<Double?, Set<SmartIntent>> {
    val tokens = smartGenreTokens(genre)
    if (tokens.isEmpty()) return null to emptySet()
    val known = tokens.mapNotNull { smartGenreProfiles[it] }
    if (known.isEmpty()) return null to emptySet()
    val intents = LinkedHashSet<SmartIntent>()
    known.forEach { intents.addAll(it.intents) }
    return known.sumOf { it.energy } / known.size to intents
}

fun deriveMoodProfile(state: LibraryState, seeds: List<Track>): MoodProfile {
    val uniqueSeeds = seeds.distinctBy { it.id }.sortedBy { it.id }
    val genreWeights = HashMap<String, Double>()
    val intents = LinkedHashSet<SmartIntent>()
    val decades = LinkedHashSet<Int>()
    var energySum = 0.0
    var energyCount = 0
    for (seed in uniqueSeeds) {
        val facets = state.facets(seed)
        val tokens = smartGenreTokens(facets.genre)
        if (tokens.isNotEmpty()) {
            val weight = 1.0 / tokens.size
            for (token in tokens) genreWeights[token] = (genreWeights[token] ?: 0.0) + weight
        }
        val (energy, seedIntents) = smartKnownGenreProfile(facets.genre)
        if (energy != null) {
            energySum += energy
            energyCount += 1
        }
        intents.addAll(seedIntents)
        decadeStart(facets.year)?.let { decades.add(it) }
    }
    val genres =
        genreWeights.entries
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .map { it.key }
    return MoodProfile(
        genres = genres,
        energy = if (energyCount > 0) energySum / energyCount else null,
        intents = SmartIntent.entries.filter { it in intents }.toCollection(LinkedHashSet()),
        decades = decades.sorted().toSet(),
        seedIds = seeds.map { it.id }.toSet(),
    )
}

private data class SmartTrackFields(
    val title: String,
    val titleTokens: List<String>,
    val artist: String,
    val artistTokens: List<String>,
    val album: String,
    val albumTokens: List<String>,
    val genre: String,
    val genreTokens: List<String>,
    val source: String,
    val sourceTokens: List<String>,
)

private fun smartTrackFields(state: LibraryState, track: Track, facets: TrackFacets): SmartTrackFields {
    fun tokens(value: String) = if (value.isEmpty()) emptyList() else value.split(' ')
    val title = normalizeSmartText(track.title)
    val artist = normalizeSmartText(track.artist)
    val album = normalizeSmartText(state.albumTitleByTrack[track.id].orEmpty())
    val genre = normalizeSmartText(facets.genre)
    val source = normalizeSmartText(track.source)
    return SmartTrackFields(
        title = title,
        titleTokens = tokens(title),
        artist = artist,
        artistTokens = tokens(artist),
        album = album,
        albumTokens = tokens(album),
        genre = genre,
        genreTokens = tokens(genre),
        source = source,
        sourceTokens = tokens(source),
    )
}

private fun smartFieldMatches(normalized: String, tokens: List<String>, keyword: String): Boolean =
    keyword.isNotEmpty() &&
        (normalized == keyword || tokens.any { it == keyword } || normalized.contains(keyword))

private fun smartMatchesAnyField(fields: SmartTrackFields, keyword: String): Boolean =
    smartFieldMatches(fields.title, fields.titleTokens, keyword) ||
        smartFieldMatches(fields.artist, fields.artistTokens, keyword) ||
        smartFieldMatches(fields.album, fields.albumTokens, keyword) ||
        smartFieldMatches(fields.genre, fields.genreTokens, keyword) ||
        smartFieldMatches(fields.source, fields.sourceTokens, keyword)

private fun smartFieldTokenLists(fields: SmartTrackFields): List<List<String>> =
    listOf(
        fields.titleTokens,
        fields.artistTokens,
        fields.albumTokens,
        fields.genreTokens,
        fields.sourceTokens,
    )

private fun smartContainsTokenSequence(tokens: List<String>, phrase: List<String>): Boolean {
    if (phrase.isEmpty() || phrase.size > tokens.size) return false
    for (start in 0..tokens.size - phrase.size) {
        var matched = true
        for (offset in phrase.indices) {
            if (tokens[start + offset] != phrase[offset]) {
                matched = false
                break
            }
        }
        if (matched) return true
    }
    return false
}

private fun smartFieldMatchesGenre(fields: SmartTrackFields, canonical: String): Boolean {
    if (canonical.isEmpty()) return false
    val normalized = normalizeSmartText(canonical)
    if (normalized.isNotEmpty() && smartMatchesAnyField(fields, normalized)) return true
    for (tokens in smartFieldTokenLists(fields)) {
        if (tokens.any { normalizeSmartGenre(it) == canonical }) return true
        for ((phrase, mapped) in smartGenrePhrases) {
            if (mapped == canonical && smartContainsTokenSequence(tokens, phrase)) return true
        }
    }
    return false
}

private fun smartFieldIntents(fields: SmartTrackFields): Set<SmartIntent> {
    val result = linkedSetOf<SmartIntent>()
    for (tokens in smartFieldTokenLists(fields)) {
        for (token in tokens) {
            smartIntentAliases[token]?.let { result += it }
            smartEnergyAliases[token]?.let { result += it }
        }
        for ((phrase, intent) in smartIntentPhrases) {
            if (intent != null && smartContainsTokenSequence(tokens, phrase)) result += intent
        }
    }
    return result
}

private fun smartExcludedGenreMatches(
    fields: SmartTrackFields,
    trackGenres: List<String>,
    excludedGenres: Collection<String>,
): Boolean {
    val canonical = excludedGenres.map { normalizeSmartGenre(it) }.filter { it.isNotEmpty() }.toSet()
    if (canonical.isEmpty()) return false
    return trackGenres.any { it in canonical } ||
        canonical.any { smartFieldMatchesGenre(fields, it) }
}

private fun smartExcludedIntentMatches(
    fields: SmartTrackFields,
    genre: String,
    excludedIntents: Set<SmartIntent>,
): Boolean {
    if (excludedIntents.isEmpty()) return false
    val profileIntents = smartGenreProfile(genre).intents
    if (excludedIntents.any { it in profileIntents }) return true
    val fieldIntents = smartFieldIntents(fields)
    return excludedIntents.any { it in fieldIntents }
}

private fun smartKeywordScore(fields: SmartTrackFields, keywords: List<String>): Double {
    var score = 0.0
    for (keyword in keywords) {
        if (keyword.isEmpty()) continue
        score +=
            when {
                fields.title == keyword -> 50.0
                fields.titleTokens.any { it == keyword } -> 30.0
                fields.title.contains(keyword) -> 20.0
                else -> 0.0
            }
        score +=
            when {
                fields.artist == keyword -> 40.0
                fields.artistTokens.any { it == keyword } -> 22.0
                fields.artist.contains(keyword) -> 14.0
                else -> 0.0
            }
        score +=
            when {
                fields.album == keyword -> 35.0
                fields.albumTokens.any { it == keyword } -> 20.0
                fields.album.contains(keyword) -> 12.0
                else -> 0.0
            }
        if (smartFieldMatches(fields.genre, fields.genreTokens, keyword)) score += 8.0
        if (smartFieldMatches(fields.source, fields.sourceTokens, keyword)) score += 5.0
    }
    return score
}

private fun smartIsEmptyQuery(query: SmartQuery): Boolean =
    query.years.isEmpty() &&
        query.decades.isEmpty() &&
        query.excludedYears.isEmpty() &&
        query.excludedDecades.isEmpty() &&
        query.genres.isEmpty() &&
        query.excludedGenres.isEmpty() &&
        query.keywords.isEmpty() &&
        query.excludedKeywords.isEmpty() &&
        query.intents.isEmpty() &&
        query.excludedIntents.isEmpty() &&
        query.durationMinSec == null &&
        query.durationMaxSec == null &&
        !query.offlineOnly &&
        !query.likedOnly

private fun smartHasContradictoryFilters(query: SmartQuery): Boolean {
    val requestedGenres =
        query.genres.map { normalizeSmartGenre(it) }.filter { it.isNotEmpty() }.toSet()
    if (requestedGenres.isNotEmpty()) {
        val excludedGenres =
            query.excludedGenres
                .map { normalizeSmartGenre(it) }
                .filter { it.isNotEmpty() }
                .toSet()
        if (requestedGenres.any { it in excludedGenres }) return true
    }
    if (query.years.isNotEmpty()) {
        val excludedYears = query.excludedYears
        val excludedDecades = query.excludedDecades
        val allExcluded =
            query.years.all { year ->
                year in excludedYears || decadeStart(year)?.let { it in excludedDecades } == true
            }
        if (allExcluded) return true
    }
    if (query.decades.isNotEmpty() && query.decades.all { it in query.excludedDecades }) {
        return true
    }
    return false
}

private fun smartHasPositiveFilters(query: SmartQuery): Boolean =
    query.genres.isNotEmpty() || query.years.isNotEmpty() || query.decades.isNotEmpty()

private val smartRelatedGenres: Map<String, List<String>> =
    mapOf(
        "disco" to listOf("dance", "funk", "electronic", "pop"),
        "dance" to listOf("electronic", "disco", "house", "pop"),
        "electronic" to listOf("dance", "house", "techno", "trance"),
        "rock" to listOf("alternative", "punk", "metal", "indie"),
        "metal" to listOf("rock", "punk"),
        "pop" to listOf("dance", "indie", "rock"),
        "jazz" to listOf("blues", "soul", "bossa nova"),
        "funk" to listOf("disco", "soul", "rnb"),
        "soul" to listOf("funk", "rnb", "disco"),
        "hip-hop" to listOf("rnb", "trap", "urban"),
        "house" to listOf("electronic", "dance", "techno"),
        "techno" to listOf("electronic", "house", "trance"),
    )

private fun smartDuplicateRank(track: Track): Int =
    when {
        track.local && !track.temporary -> 3
        track.local -> 2
        track.available -> 1
        else -> 0
    }

private fun smartCollapseDuplicates(state: LibraryState, candidates: List<Track>): List<Track> {
    val ordered =
        candidates.sortedWith(
            compareByDescending<Track> { smartDuplicateRank(it) }.thenBy { it.id }
        )
    val representatives = LinkedHashMap<String, Track>()
    for (track in ordered) {
        representatives.putIfAbsent(state.duplicates.key(track.id), track)
    }
    return representatives.values.map(state.duplicates::display)
}

private fun smartTrackScore(
    state: LibraryState,
    track: Track,
    query: SmartQuery,
    relaxed: Boolean = false,
): Double {
    val facets = state.facets(track)
    val fields = smartTrackFields(state, track, facets)
    var score = smartKeywordScore(fields, query.keywords)
    val requestedGenres =
        query.genres.map { normalizeSmartGenre(it) }.filter { it.isNotEmpty() }.distinct()
    val trackGenres = smartGenreTokens(facets.genre).toSet()
    if (requestedGenres.isNotEmpty()) {
        val matched = requestedGenres.count { it in trackGenres }
        if (relaxed) {
            score += matched * 45.0
            if (matched == requestedGenres.size && trackGenres == requestedGenres.toSet()) {
                score += 10.0
            }
            var relatedScore = 0.0
            for (requested in requestedGenres) {
                val related = smartRelatedGenres[requested].orEmpty()
                for ((index, relatedGenre) in related.withIndex()) {
                    if (relatedGenre in trackGenres) {
                        val boost = (30.0 - index * 4.0).coerceAtLeast(12.0)
                        if (boost > relatedScore) relatedScore = boost
                    }
                }
                val term = normalizeSmartText(requested)
                if (term.isNotEmpty()) {
                    if (fields.title == term) {
                        score += 20.0
                    } else if (fields.titleTokens.any { it == term } || fields.title.contains(term)) {
                        score += 14.0
                    }
                    if (fields.album == term) {
                        score += 14.0
                    } else if (fields.albumTokens.any { it == term } || fields.album.contains(term)) {
                        score += 9.0
                    }
                }
            }
            score += relatedScore
            val requestedProfiles =
                requestedGenres.mapNotNull { smartGenreProfiles[it] }
            if (requestedProfiles.isNotEmpty() && facets.genre.isNotBlank()) {
                val targetIntents = requestedProfiles.flatMap { it.intents }.toSet()
                val targetEnergy = requestedProfiles.sumOf { it.energy } / requestedProfiles.size
                val profile = smartGenreProfile(facets.genre)
                if (targetIntents.isNotEmpty() && profile.intents.isNotEmpty()) {
                    val overlap = profile.intents.count { it in targetIntents }
                    score += overlap.toDouble() / targetIntents.size * 12.0
                }
                score += (1.0 - abs(profile.energy - targetEnergy)).coerceIn(0.0, 1.0) * 6.0
            }
        } else {
            score += matched * 25.0
            if (matched == requestedGenres.size && trackGenres == requestedGenres.toSet()) {
                score += 6.0
            }
        }
    }
    if (relaxed) {
        if (query.years.isNotEmpty() && facets.year in query.years) {
            score += 30.0
        }
        if (query.decades.isNotEmpty()) {
            val decade = decadeStart(facets.year)
            if (decade != null && decade in query.decades) score += 28.0
        }
    }
    val profile = smartGenreProfile(facets.genre)
    if (query.intents.isNotEmpty()) {
        val matched = query.intents.count { it in profile.intents }
        val coverage = matched.toDouble() / query.intents.size
        val targetEnergy = query.intents.sumOf { smartIntentEnergy(it) } / (3.0 * query.intents.size)
        val energyScore = 1.0 - abs(profile.energy - targetEnergy)
        score += coverage * 70.0 + energyScore * 30.0
    }
    if (track.liked) score += 2.0
    score +=
        when {
            track.local && !track.temporary -> 0.3
            track.local -> 0.2
            track.available -> 0.1
            else -> 0.0
        }
    return score
}

private fun smartMixTracks(ranked: List<Track>, options: SmartMixOptions): List<Track> {
    if (options.mixLimit <= 0 || options.maxPerArtist <= 0) return emptyList()
    val mix = ArrayList<Track>(minOf(options.mixLimit, ranked.size))
    val counts = HashMap<String, Int>()
    val seen = HashSet<String>()
    for (track in ranked) {
        if (mix.size >= options.mixLimit) break
        if (!seen.add(track.id)) continue
        val artist = ArtistCatalog.normalize(track.artist)
        val count = counts[artist] ?: 0
        if (count >= options.maxPerArtist) continue
        counts[artist] = count + 1
        mix.add(track)
    }
    return mix
}

private fun moodContinuationScore(state: LibraryState, track: Track, profile: MoodProfile): Double {
    val facets = state.facets(track)
    val profileGenres = profile.genres.toSet()
    val candidateGenres = smartGenreTokens(facets.genre).toSet()
    var score = 0.0
    if (profileGenres.isNotEmpty() && candidateGenres.isNotEmpty()) {
        val overlap = candidateGenres.count { it in profileGenres }
        val union = profileGenres.size + candidateGenres.size - overlap
        val jaccard = if (union > 0) overlap.toDouble() / union else 0.0
        val coverage = overlap.toDouble() / profileGenres.size
        score += coverage * 30.0 + jaccard * 20.0
    }
    val (candidateEnergy, candidateIntents) = smartKnownGenreProfile(facets.genre)
    if (profile.intents.isNotEmpty() && candidateIntents.isNotEmpty()) {
        val matched = candidateIntents.count { it in profile.intents }
        score += matched.toDouble() / profile.intents.size * 30.0
    }
    if (profile.energy != null && candidateEnergy != null) {
        score += (1.0 - abs(profile.energy - candidateEnergy)).coerceIn(0.0, 1.0) * 20.0
    }
    val candidateDecade = decadeStart(facets.year)
    if (candidateDecade != null && profile.decades.isNotEmpty()) {
        if (candidateDecade in profile.decades) {
            score += 8.0
        } else {
            val nearest = profile.decades.minOf { abs(it - candidateDecade) }
            score += 8.0 / (1.0 + nearest / 10.0)
        }
    }
    if (track.liked) score += 0.3
    score +=
        when {
            track.local && !track.temporary -> 0.3
            track.local -> 0.2
            track.available -> 0.1
            else -> 0.0
        }
    return score
}

private const val MOOD_CONTINUATION_MAX_LIMIT = 25

private fun smartShuffleSeed(rawQuery: String): Long {
    var hash = -3750763034362895579L
    for (char in normalizeSmartText(rawQuery)) {
        hash = hash xor char.code.toLong()
        hash *= 1099511628211L
    }
    return hash
}

object SmartMix {
    fun shuffleTracks(tracks: List<Track>, query: String): List<Track> {
        if (tracks.size <= 1) return tracks.toList()
        val result = tracks.toMutableList()
        val random = java.util.Random(smartShuffleSeed(query))
        for (index in result.lastIndex downTo 1) {
            val swap = random.nextInt(index + 1)
            val current = result[index]
            result[index] = result[swap]
            result[swap] = current
        }
        return result
    }

    private data class ParsedQuery(
        val query: SmartQuery,
        val identityTokens: List<String>,
    )

    fun parseQuery(raw: String): SmartQuery = parseQueryInternal(raw).query

    private fun parseQueryInternal(raw: String): ParsedQuery {
        val tokens = smartTokens(raw)
        if (tokens.isEmpty()) return ParsedQuery(SmartQuery(), emptyList())

        val years = linkedSetOf<Int>()
        val decades = linkedSetOf<Int>()
        val excludedYears = linkedSetOf<Int>()
        val excludedDecades = linkedSetOf<Int>()
        val genres = ArrayList<String>()
        val excludedGenres = linkedSetOf<String>()
        val keywords = ArrayList<String>()
        val excludedKeywords = linkedSetOf<String>()
        val intents = linkedSetOf<SmartIntent>()
        val excludedIntents = linkedSetOf<SmartIntent>()
        var durationMinSec: Int? = null
        var durationMaxSec: Int? = null
        var offlineOnly = false
        var likedOnly = false
        val identityTokens = ArrayList<String>()

        fun addPositiveTokens(start: Int, length: Int) {
            val end = minOf(start + length, tokens.size)
            for (index in start until end) {
                val token = tokens[index]
                if (token !in smartStopwords && token !in smartNegations) identityTokens += token
            }
        }

        var negating = false
        var negatedSemantic = false

        fun resetNegation() {
            negating = false
            negatedSemantic = false
        }

        fun addKeyword(token: String) {
            if (negating) {
                excludedKeywords.add(token)
                negatedSemantic = true
            } else if (token !in keywords) {
                keywords.add(token)
            }
        }

        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            if (token == "no") {
                val directMatch = matchSmartAt(tokens, index)
                if (directMatch == null || directMatch.type == SmartMatchType.STOP) {
                    val nextMatch =
                        if (index + 1 < tokens.size) matchSmartAt(tokens, index + 1) else null
                    if (
                        nextMatch != null &&
                            nextMatch.type != SmartMatchType.STOP
                    ) {
                        negating = true
                        negatedSemantic = false
                    } else if (
                        negating && negatedSemantic && token !in smartNegationContinuations
                    ) {
                        resetNegation()
                    }
                    index += 1
                    continue
                }
            }
            val match = matchSmartAt(tokens, index)
            if (match == null) {
                if (token in smartNegations) {
                    negating = true
                    negatedSemantic = false
                } else {
                    if (!negating) addPositiveTokens(index, 1)
                    addKeyword(token)
                }
                index += 1
                continue
            }
            val negated = negating && !negatedSemantic
            when (match.type) {
                SmartMatchType.STOP -> {
                    if (negating && negatedSemantic && token !in smartNegationContinuations) {
                        resetNegation()
                    }
                }
                SmartMatchType.GENRE -> {
                    if (!negating) addPositiveTokens(index, match.length)
                    val genre = match.text
                    if (genre.isNotEmpty()) {
                        if (negating) {
                            excludedGenres.add(genre)
                            negatedSemantic = true
                        } else if (genre !in genres) {
                            genres.add(genre)
                        }
                    }
                }
                SmartMatchType.INTENT -> {
                    if (!negating) addPositiveTokens(index, match.length)
                    val intent = match.intent
                    if (intent != null) {
                        if (negating) {
                            excludedIntents.add(intent)
                            negatedSemantic = true
                        } else {
                            intents.add(intent)
                        }
                    } else if (negating) {
                        negatedSemantic = true
                    }
                }
                SmartMatchType.DECADE -> {
                    if (!negated) addPositiveTokens(index, match.length)
                    if (negated) excludedDecades.add(match.value) else decades.add(match.value)
                    resetNegation()
                }
                SmartMatchType.YEAR -> {
                    if (!negated) addPositiveTokens(index, match.length)
                    if (negated) excludedYears.add(match.value) else years.add(match.value)
                    resetNegation()
                }
                SmartMatchType.DURATION_MAX -> {
                    // A directly negated duration is ignored rather than becoming a positive
                    // upper bound; duration negation has no reliable complementary hard filter.
                    if (!negated) {
                        addPositiveTokens(index, match.length)
                        durationMaxSec =
                            durationMaxSec?.let { minOf(it, match.value) } ?: match.value
                    }
                    resetNegation()
                }
                SmartMatchType.DURATION_MIN -> {
                    if (!negated) {
                        addPositiveTokens(index, match.length)
                        durationMinSec =
                            durationMinSec?.let { maxOf(it, match.value) } ?: match.value
                    }
                    resetNegation()
                }
                SmartMatchType.OFFLINE -> {
                    // "sem offline" is ignored instead of accidentally requiring offline tracks.
                    if (!negated) {
                        addPositiveTokens(index, match.length)
                        offlineOnly = true
                    }
                    resetNegation()
                }
                SmartMatchType.LIKED -> {
                    // "sem favoritas" is ignored instead of accidentally requiring liked tracks.
                    if (!negated) {
                        addPositiveTokens(index, match.length)
                        likedOnly = true
                    }
                    resetNegation()
                }
            }
            index += match.length
        }

        return ParsedQuery(
            query =
                SmartQuery(
                    years = years,
                    decades = decades,
                    genres = genres,
                    excludedGenres = excludedGenres,
                    keywords = keywords,
                    excludedKeywords = excludedKeywords,
                    intents = intents,
                    excludedIntents = excludedIntents,
                    durationMinSec = durationMinSec,
                    durationMaxSec = durationMaxSec,
                    offlineOnly = offlineOnly,
                    likedOnly = likedOnly,
                    excludedYears = excludedYears,
                    excludedDecades = excludedDecades,
                ),
            identityTokens = identityTokens.distinct(),
        )
    }

    fun search(
        state: LibraryState,
        rawQuery: String,
        options: SmartMixOptions = SmartMixOptions(),
    ): SmartMixResult {
        val parsedResult = parseQueryInternal(rawQuery)
        val parsed = parsedResult.query
        fun noMatch() =
            SmartMixResult(
                tracks = emptyList(),
                mixTracks = emptyList(),
                parsed = parsed,
                fallback = SmartMixFallback.NO_MATCH,
                relaxed = false,
            )
        if (smartIsEmptyQuery(parsed)) return noMatch()
        if (smartHasContradictoryFilters(parsed)) return noMatch()

        val base = ArrayList<Track>()
        val seenIds = HashSet<String>()
        for (track in state.tracks) {
            if (!track.inLibrary) continue
            if (!(track.local || track.available)) continue
            if (seenIds.add(track.id)) base.add(track)
        }

        fun matchesQuery(track: Track, relaxedFilters: Boolean): Boolean {
            if (parsed.offlineOnly && !(track.local && !track.temporary)) return false
            if (parsed.likedOnly && !track.liked) return false
            val facets = state.facets(track)
            val fields by lazy { smartTrackFields(state, track, facets) }
            if (!relaxedFilters) {
                if (parsed.years.isNotEmpty() && facets.year !in parsed.years) return false
                if (parsed.decades.isNotEmpty()) {
                    val decade = decadeStart(facets.year)
                    if (decade == null || decade !in parsed.decades) return false
                }
            }
            if (parsed.excludedYears.isNotEmpty() && facets.year in parsed.excludedYears) {
                return false
            }
            if (parsed.excludedDecades.isNotEmpty()) {
                val decade = decadeStart(facets.year)
                if (decade != null && decade in parsed.excludedDecades) return false
            }
            val trackGenres = smartGenreTokens(facets.genre)
            if (!relaxedFilters && parsed.genres.isNotEmpty()) {
                val requested =
                    parsed.genres.map { normalizeSmartGenre(it) }.filter { it.isNotEmpty() }.distinct()
                val genreSet = trackGenres.toSet()
                if (!requested.all { it in genreSet }) return false
            }
            if (
                parsed.excludedGenres.isNotEmpty() &&
                    smartExcludedGenreMatches(fields, trackGenres, parsed.excludedGenres)
            ) {
                return false
            }
            if (parsed.durationMinSec != null || parsed.durationMaxSec != null) {
                if (track.duration <= 0) return false
                parsed.durationMinSec?.let { if (track.duration < it) return false }
                parsed.durationMaxSec?.let { if (track.duration > it) return false }
            }
            if (parsed.excludedKeywords.isNotEmpty()) {
                if (parsed.excludedKeywords.any { smartMatchesAnyField(fields, it) }) return false
            }
            if (
                parsed.excludedIntents.isNotEmpty() &&
                    smartExcludedIntentMatches(fields, facets.genre, parsed.excludedIntents)
            ) {
                return false
            }
            return true
        }

        fun rankTracks(tracks: List<Track>, relaxedFilters: Boolean = false): List<Track> =
            tracks
                .map { track -> track to smartTrackScore(state, track, parsed, relaxedFilters) }
                .sortedWith(
                    compareByDescending<Pair<Track, Double>> { it.second }
                        .thenBy { ArtistCatalog.normalize(it.first.artist) }
                        .thenBy { normalizeSmartText(it.first.title) }
                        .thenBy { it.first.id }
                )
                .map { it.first }

        val rawTokens = parsedResult.identityTokens
        if (rawTokens.isNotEmpty()) {
            val identityTracks = ArrayList<Track>()
            for (track in base) {
                if (parsed.offlineOnly && !(track.local && !track.temporary)) continue
                if (parsed.likedOnly && !track.liked) continue
                val facets = state.facets(track)
                if (parsed.years.isNotEmpty() && facets.year !in parsed.years) continue
                if (parsed.decades.isNotEmpty()) {
                    val decade = decadeStart(facets.year)
                    if (decade == null || decade !in parsed.decades) continue
                }
                if (parsed.excludedYears.isNotEmpty() && facets.year in parsed.excludedYears) continue
                if (parsed.excludedDecades.isNotEmpty()) {
                    val decade = decadeStart(facets.year)
                    if (decade != null && decade in parsed.excludedDecades) continue
                }
                val fields = smartTrackFields(state, track, facets)
                if (
                    parsed.excludedGenres.isNotEmpty() &&
                        smartExcludedGenreMatches(
                            fields,
                            smartGenreTokens(facets.genre),
                            parsed.excludedGenres,
                        )
                ) {
                    continue
                }
                val durationMin = parsed.durationMinSec
                val durationMax = parsed.durationMaxSec
                if (durationMin != null || durationMax != null) {
                    if (track.duration <= 0) continue
                    if (durationMin != null && track.duration < durationMin) continue
                    if (durationMax != null && track.duration > durationMax) continue
                }
                if (
                    parsed.excludedKeywords.isNotEmpty() &&
                    parsed.excludedKeywords.any { smartMatchesAnyField(fields, it) }
                ) {
                    continue
                }
                if (
                    parsed.excludedIntents.isNotEmpty() &&
                        smartExcludedIntentMatches(fields, facets.genre, parsed.excludedIntents)
                ) {
                    continue
                }
                if (
                    rawTokens.all { token ->
                        token in fields.titleTokens ||
                            token in fields.artistTokens ||
                            token in fields.albumTokens
                    }
                ) {
                    identityTracks.add(track)
                }
            }
            if (identityTracks.isNotEmpty()) {
                val identityCollapsed =
                    if (options.hideDuplicates) {
                        smartCollapseDuplicates(state, identityTracks)
                    } else {
                        identityTracks
                    }
                val ranked = rankTracks(identityCollapsed)
                val limit = options.limit.coerceAtLeast(0)
                return SmartMixResult(
                    tracks = if (limit == 0) emptyList() else ranked.take(limit),
                    mixTracks = smartMixTracks(ranked, options),
                    parsed = parsed,
                    fallback = SmartMixFallback.NONE,
                    relaxed = false,
                )
            }
        }

        val filtered = base.filter { matchesQuery(it, relaxedFilters = false) }
        val collapsed =
            if (options.hideDuplicates) smartCollapseDuplicates(state, filtered) else filtered
        if (collapsed.isEmpty()) {
            if (!smartHasPositiveFilters(parsed)) return noMatch()
            val relaxedFiltered = base.filter { matchesQuery(it, relaxedFilters = true) }
            val relaxedCollapsed =
                if (options.hideDuplicates) {
                    smartCollapseDuplicates(state, relaxedFiltered)
                } else {
                    relaxedFiltered
                }
            if (relaxedCollapsed.isEmpty()) return noMatch()
            val ranked = rankTracks(relaxedCollapsed, relaxedFilters = true)
            val limit = options.limit.coerceAtLeast(0)
            return SmartMixResult(
                tracks = if (limit == 0) emptyList() else ranked.take(limit),
                mixTracks = smartMixTracks(ranked, options),
                parsed = parsed,
                fallback = SmartMixFallback.RELAXED_FILTERS,
                relaxed = true,
            )
        }

        val candidates: List<Track>
        var fallback = SmartMixFallback.NONE
        var relaxed = false
        if (parsed.keywords.isNotEmpty()) {
            fun fieldsFor(track: Track) =
                smartTrackFields(state, track, state.facets(track))

            val keywordMatched =
                collapsed.filter { track ->
                    val fields = fieldsFor(track)
                    parsed.keywords.any { smartMatchesAnyField(fields, it) }
                }
            val positiveSemantic =
                parsed.genres.isNotEmpty() ||
                    parsed.intents.isNotEmpty() ||
                    parsed.years.isNotEmpty() ||
                    parsed.decades.isNotEmpty() ||
                    parsed.durationMinSec != null ||
                    parsed.durationMaxSec != null ||
                    parsed.offlineOnly ||
                    parsed.likedOnly
            val identityKeywords =
                parsed.keywords.filter { keyword ->
                    collapsed.any { track ->
                        val fields = fieldsFor(track)
                        keyword in fields.artistTokens ||
                            fields.title == keyword ||
                            fields.album == keyword
                    }
                }
            if (identityKeywords.isNotEmpty()) {
                candidates =
                    collapsed.filter { track ->
                        val fields = fieldsFor(track)
                        identityKeywords.all { smartMatchesAnyField(fields, it) }
                    }
                if (candidates.isEmpty()) return noMatch()
                fallback = SmartMixFallback.NONE
            } else if (positiveSemantic) {
                candidates = collapsed
                if (keywordMatched.isEmpty()) {
                    fallback = SmartMixFallback.RELAXED_KEYWORDS
                    relaxed = true
                }
            } else if (keywordMatched.isEmpty()) {
                candidates = collapsed
                fallback = SmartMixFallback.RELAXED_KEYWORDS
                relaxed = true
            } else if (
                (keywordMatched.size < 5 && collapsed.size > keywordMatched.size) ||
                    keywordMatched.size * 2 < collapsed.size
            ) {
                candidates = collapsed
                fallback = SmartMixFallback.RELAXED_KEYWORDS
                relaxed = true
            } else {
                candidates = keywordMatched
            }
        } else {
            candidates = collapsed
        }

        val ranked = rankTracks(candidates)
        val limit = options.limit.coerceAtLeast(0)
        return SmartMixResult(
            tracks = if (limit == 0) emptyList() else ranked.take(limit),
            mixTracks = smartMixTracks(ranked, options),
            parsed = parsed,
            fallback = fallback,
            relaxed = relaxed,
        )
    }

    /**
     * Deterministically continues the mood of [seeds] from the local [state].
     *
     * Only playable library tracks are eligible. Excluded IDs always remove matching tracks;
     * with duplicate hiding enabled, every duplicate-group alias of an excluded ID (and of a
     * seed) is excluded too. Excluded artists are compared with [ArtistCatalog.normalize]
     * (blank is one group). Options limit is clamped to 0..25, and non-positive limits or
     * artist caps return an empty exhausted result. [MoodContinuationResult.exhausted] is true
     * only when the eligible candidate pool is exhausted: no eligible unselected candidate
     * remains after exclusions, duplicates and playability filtering (including empty pools).
     * Selecting fewer tracks than the effective limit or per-artist cap while eligible
     * candidates remain does not exhaust the pool. Hard exclusions, no-repeat and duplicate
     * rules are never relaxed.
     */
    fun continueMood(
        state: LibraryState,
        seeds: List<Track>,
        excludedIds: Set<String> = emptySet(),
        excludedArtists: Set<String> = emptySet(),
        options: MoodContinuationOptions = MoodContinuationOptions(),
    ): MoodContinuationResult {
        val profile = deriveMoodProfile(state, seeds)
        val limit = options.limit.coerceIn(0, MOOD_CONTINUATION_MAX_LIMIT)
        if (limit <= 0 || options.maxPerArtist <= 0) {
            return MoodContinuationResult(emptyList(), profile, true)
        }
        val blockedIds = excludedIds + profile.seedIds
        val blockedGroups =
            if (options.hideDuplicates) blockedIds.map { state.duplicates.key(it) }.toSet()
            else emptySet()
        val excludedArtistKeys = excludedArtists.map { ArtistCatalog.normalize(it) }.toSet()
        val seenBaseIds = HashSet<String>()
        val filtered = ArrayList<Track>()
        for (track in state.tracks) {
            if (!track.inLibrary) continue
            if (!(track.local || track.available)) continue
            if (!seenBaseIds.add(track.id)) continue
            if (track.id in blockedIds) continue
            if (options.hideDuplicates && state.duplicates.key(track.id) in blockedGroups) continue
            if (ArtistCatalog.normalize(track.artist) in excludedArtistKeys) continue
            filtered.add(track)
        }
        val candidates =
            if (options.hideDuplicates) smartCollapseDuplicates(state, filtered) else filtered
        val ranked =
            candidates
                .map { track -> track to moodContinuationScore(state, track, profile) }
                .sortedWith(
                    compareByDescending<Pair<Track, Double>> { it.second }
                        .thenBy { ArtistCatalog.normalize(it.first.artist) }
                        .thenBy { normalizeSmartText(it.first.title) }
                        .thenBy { it.first.id }
                )
                .map { it.first }
        val selected = ArrayList<Track>()
        val counts = HashMap<String, Int>()
        val selectedIds = HashSet<String>()
        val selectedGroups = HashSet<String>()
        for (track in ranked) {
            if (selected.size >= limit) break
            if (track.id in selectedIds) continue
            if (options.hideDuplicates && !selectedGroups.add(state.duplicates.key(track.id))) continue
            val artist = ArtistCatalog.normalize(track.artist)
            val count = counts[artist] ?: 0
            if (count >= options.maxPerArtist) continue
            counts[artist] = count + 1
            selectedIds.add(track.id)
            selected.add(track)
        }
        val exhausted = ranked.isEmpty() || selected.size >= ranked.size
        return MoodContinuationResult(selected, profile, exhausted)
    }
}
