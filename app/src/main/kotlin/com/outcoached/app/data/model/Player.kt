package com.outcoached.app.data.model

data class PlayerStats(
    val typeBets: Long = 0,
    val typeCorrect: Long = 0,
    val typeWrong: Long = 0,
    val resultCorrect: Long = 0,
)

data class Player(
    val displayName: String = "",
    val balance: Long = 0,
    val stats: PlayerStats = PlayerStats(),
)
