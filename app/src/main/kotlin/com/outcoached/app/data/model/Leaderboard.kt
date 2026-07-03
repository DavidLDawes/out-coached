package com.outcoached.app.data.model

import com.google.firebase.Timestamp

data class LeaderboardBalanceEntry(
    val uid: String = "",
    val name: String = "",
    val balance: Long = 0,
)

data class LeaderboardAccuracyEntry(
    val uid: String = "",
    val name: String = "",
    val wrong: Long = 0,
)

data class LeaderboardAccuracy(
    val mode: String = "perfect-count", // perfect-count | top5
    val perfectCount: Long? = null,
    val entries: List<LeaderboardAccuracyEntry>? = null,
    val tieNote: String? = null,
)

data class Leaderboard(
    val topBalance: List<LeaderboardBalanceEntry> = emptyList(),
    val accuracy: LeaderboardAccuracy = LeaderboardAccuracy(),
    val updatedAt: Timestamp? = null,
)
