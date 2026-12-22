package app.aurora.launcher

/**
 * What is remembered about how far you watched. Everything starts from the beginning, so a title that is only opened
 * for a moment must not lose the place (or the "watched" mark) it already had. No Android in here: it can be tested on a PC.
 */
object Watch {
    /** Less than this and it was only opened, not watched. */
    const val STARTED = 0.02f
    /** From here on it counts as watched. */
    const val DONE = 0.95f

    /** Stopped during the credits. */
    fun credits(pos: Long, dur: Long) =
        dur > 10 * 60_000 && (dur - pos <= minOf(5 * 60_000L, (dur * 0.12).toLong()) || pos >= dur * 0.93)

    /** How long a title must play from the beginning before its old place is given up. */
    fun enough(dur: Long) = minOf(3 * 60_000L, dur / 10)

    /**
     * The position to save, or null to leave the old one. [oldPos]/[oldDur]: what was saved before this viewing (0 if nothing);
     * [played]: how long it has really played now; [continued]: you pressed OK to go on from the old place.
     */
    fun toSave(oldPos: Long, oldDur: Long, pos: Long, dur: Long, played: Long, continued: Boolean, finished: Boolean): Long? = when {
        finished -> dur
        oldDur > 0 && oldPos >= oldDur * STARTED && pos < oldPos && !continued && played < enough(dur) -> null
        credits(pos, dur) -> dur
        else -> pos
    }
}
