package com.outcoached.app.data.model

// Mirrors DESIGN.md §6 / the backend's functions/src/types.ts. Keep both in
// sync when the schema changes — see CLAUDE.md's closing convention note.

object GameStatus {
    const val SCHEDULED = "scheduled"
    const val LIVE = "live"
    const val HALFTIME = "halftime"
    const val FINAL = "final"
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
)

data class Game(
    val status: String = "scheduled", // scheduled | live | halftime | final
    val config: GameConfig = GameConfig(),
    val currentPlayId: String = "",
    val period: String = "",
    val operatorUids: List<String> = emptyList(),
)
