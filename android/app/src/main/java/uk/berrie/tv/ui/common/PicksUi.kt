package uk.berrie.tv.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.Picks
import uk.berrie.tv.data.TasteCard
import uk.berrie.tv.data.T
import uk.berrie.tv.player.PlayerActivity

/** What Berrie picks does on Android (phone and TV); the rules are in data/Picks.kt. */
object PicksActions {
    /** The trailer in the YouTube app, or else the browser. */
    fun trailer(ctx: Context, state: AppState, c: TasteCard) {
        val url = c.trailerUrl.ifBlank { if (c.trailer.isNotBlank()) "https://www.youtube.com/watch?v=" + c.trailer else return }
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            state.say(T("“%s” cannot be played", T("Trailer")))
        }
    }

    /** A card in the catalogue: plays like a provider film. */
    fun watch(ctx: Context, state: AppState, c: TasteCard) {
        val f = Picks.film(c) ?: run { state.say(T("“%s” cannot be played", c.title)); return }
        PlayerActivity.provider(ctx, f, 0.0)
    }
}
