package com.outcoached.app.data.model

import com.google.firebase.Timestamp

// Mirrors DESIGN.md §6/§12.5 / the backend's functions/src/types.ts. Keep
// both in sync when the schema changes — see CLAUDE.md's closing convention
// note.

object GameStatus {
    const val SCHEDULED = "scheduled"
    const val LIVE = "live"
    const val HALFTIME = "halftime"
    const val FINAL = "final"
}

/** DESIGN.md §12 rollout gate — which operating model this game runs under. */
object CrowdMode {
    const val OFF = "off"
    const val SHADOW = "shadow"
    const val LIVE = "live"
}

/** DESIGN.md §12.8 — crowd-driven Commercial/Game ad-display mode. */
object AdMode {
    const val GAME = "game"
    const val COMMERCIAL = "commercial"
}

data class BucketConfig(
    val run: List<String> = emptyList(),
    val pass: List<String> = emptyList(),
)

data class GameConfig(
    val lockWindowSeconds: Int = 10,
    val grubstake: Long = 1000,
    val minStake: Long = 1,
    val buckets: BucketConfig = BucketConfig(),
    val bustedTopUp: Boolean = true,
    // §12.5 — the client only needs the mode; burst/vote tunables are
    // backend-side concerns resolved by crowd/config.ts.
    val crowdMode: String = CrowdMode.OFF,
)

data class Game(
    val status: String = "scheduled", // scheduled | live | halftime | final
    val config: GameConfig = GameConfig(),
    val currentPlayId: String = "",
    val period: String = "",
    val operatorUids: List<String> = emptyList(),
    val scheduledStartAt: Timestamp? = null, // §12.10
    val adMode: String? = null, // §12.8 — null means "game"
    val endGameHoldUntil: Timestamp? = null, // §12.9 grace period
    val endGameHoldType: String? = null, // "end_game" | "start_ot"
) {
    val isCrowdRun: Boolean
        get() = config.crowdMode != CrowdMode.OFF
}
