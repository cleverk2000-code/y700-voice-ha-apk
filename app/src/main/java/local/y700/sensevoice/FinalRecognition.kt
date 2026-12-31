package local.y700.sensevoice

/** Accept only a provider's final callback. Interim hypotheses never dispatch actions.
 * Empty placeholders are not hypotheses: preserve the first nonblank result just
 * as in the pre-seamless path. A meaningful but unsafe/out-of-context first choice
 * cannot be rescued by a lower-ranked, unrelated alternative. */
internal object FinalRecognition {
    fun choices(raw:List<String?>,transform:(String)->String?):List<String>{
        val candidates=raw.mapNotNull{it?.trim()?.takeIf(String::isNotBlank)}
        val first=candidates.firstOrNull()?.let(transform)?.takeIf(String::isNotBlank)?:return emptyList()
        return (listOf(first)+candidates.drop(1).mapNotNull{transform(it)?.takeIf(String::isNotBlank)}).distinct().take(5)
    }
}
