package com.quickbubble.common

data class RecentAppItem(
    val packageName: String,
    val componentName: String?,
    val label: String,
    val taskId: Int,
    val userId: Int
)
