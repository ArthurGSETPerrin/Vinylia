package fr.vinylia.tv

/**
 * Toutes les vues animees se redessinent sur les MEMES vsync (les pairs) : un seul rendu
 * ecran a 30 ips au lieu de trois horloges decalees qui forcent ~60 ips sur le GPU de la TV.
 */
object Vsync {
    private const val PERIOD_NS = 16_666_667L
    fun even(frameTimeNanos: Long): Boolean = (frameTimeNanos / PERIOD_NS) and 1L == 0L
}
