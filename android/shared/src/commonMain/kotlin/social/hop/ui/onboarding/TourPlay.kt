package social.hop.ui.onboarding

import social.hop.ui.theme.HopColors
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.ThemeMode

/**
 * The theme tour playing by itself. Each theme wipes in over the one before, left to right,
 * and the next wipe starts the moment one ends; the last theme then has one step of its own
 * and the tour is over. Time only moves through [tick], so a test can play it on its own clock.
 */
internal data class TourPlay(
    val count: Int,
    /** False under reduced motion or a screen reader: the manual pager shows instead and nothing plays. */
    val auto: Boolean = true,
    /** The theme fully on screen; the app's chrome wears it. */
    val shown: Int = 0,
    /** Milliseconds into this step: the wipe to the next theme, or the last theme's moment. */
    val elapsed: Long = 0,
    /** Tapped to pause. */
    val paused: Boolean = false,
    /** The app is in the background. */
    val away: Boolean = false,
    /** The last theme has had its moment: on to the picker. */
    val ended: Boolean = false,
) {
    val playing: Boolean get() = auto && !paused && !away && !ended

    /** The theme wiping in over [shown]; null on the last. */
    val incoming: Int? get() = (shown + 1).takeIf { it < count }

    /** How far the incoming theme has wiped across, 0 to 1, linear (the screen eases it). */
    val wipe: Float get() = if (incoming == null) 0f else elapsed.toFloat() / STEP_MS

    fun tick(ms: Long): TourPlay {
        if (!playing || ms <= 0) return this
        val e = elapsed + ms
        if (e < STEP_MS) return copy(elapsed = e)
        if (incoming == null) return copy(elapsed = STEP_MS, ended = true)
        // The next wipe starts where this one overran, so they chain without a gap; a long
        // stall still moves only one theme, so none is skipped unseen.
        return copy(shown = shown + 1, elapsed = (e - STEP_MS).coerceAtMost(STEP_MS - 1))
    }

    fun togglePause(): TourPlay = copy(paused = !paused)

    fun away(away: Boolean): TourPlay = copy(away = away)

    /** Straight to the next theme (an accessibility action); past the last, the tour ends. */
    fun next(): TourPlay = if (incoming == null) copy(ended = true) else copy(shown = shown + 1, elapsed = 0)

    fun previous(): TourPlay = copy(shown = (shown - 1).coerceAtLeast(0), elapsed = 0)

    companion object {
        /** One wipe: about ten seconds for fifteen themes. */
        const val STEP_MS = 650L

        fun start(count: Int, reducedMotion: Boolean, screenReader: Boolean): TourPlay =
            TourPlay(count, auto = !reducedMotion && !screenReader)
    }
}

/** A theme in the tour, light or dark as the toggle says ([mode]) where it has both; the rest ignore it. */
internal fun tourColors(palette: HopPalette, mode: ThemeMode, systemDark: Boolean): HopColors = palette.colors(mode.isDark(systemDark))
