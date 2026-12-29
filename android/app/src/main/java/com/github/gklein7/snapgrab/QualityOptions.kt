package com.github.gklein7.snapgrab

data class QualityOption(val value: String, val label: String)

internal object QualityOptions {
    const val BEST = "best"

    /** Opções usadas enquanto a prévia não informa as resoluções reais do vídeo. */
    val defaults = listOf(
        QualityOption(BEST, "Máx."),
        QualityOption("1080p", "1080p"),
        QualityOption("720p", "720p"),
        QualityOption("480p", "480p"),
    )

    /**
     * Ajusta a qualidade escolhida às opções reais do vídeo: mantém a mesma resolução ou usa a
     * maior abaixo dela. Se todas forem maiores, usa a menor disponível.
     */
    fun reconcile(selected: String, options: List<QualityOption>, maxHeight: Int?): String {
        if (options.any { it.value == selected }) return selected
        val wanted = height(selected) ?: return BEST
        if (maxHeight != null && wanted >= maxHeight) return BEST
        val heights = options.mapNotNull { height(it.value) }
        val match = heights.filter { it <= wanted }.maxOrNull() ?: heights.minOrNull()
        return match?.let { "${it}p" } ?: BEST
    }

    private fun height(value: String): Int? = value.removeSuffix("p").toIntOrNull()
}
