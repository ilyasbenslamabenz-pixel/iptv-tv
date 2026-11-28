package ch.ilyas.iptvtv.player

import ch.ilyas.iptvtv.core.Episode
import ch.ilyas.iptvtv.core.Repo

/** Construit la file de lecture des épisodes (titres identiques partout dans l'app). */
object EpisodeQueue {
    fun key(e: Episode) = "episode:${e.id}"

    fun items(seriesName: String, seriesImage: String?, episodes: List<Episode>): List<PlayerActivity.Item> =
        episodes.map { ep ->
            PlayerActivity.Item(
                title = "$seriesName  ·  S${ep.season} E${ep.number}",
                subtitle = ep.title,
                url = Repo.api.episodeUrl(ep),
                image = ep.image ?: seriesImage,
                resumeKey = key(ep)
            )
        }
}
