package com.example.tasks

import androidx.room.Entity
import androidx.room.PrimaryKey

data class GoogleTaskList(
    val id: String,
    val title: String,
    val updated: String? = null
)

data class GoogleTaskItem(
    val id: String,
    val title: String,
    val notes: String? = null,
    val status: String = "needsAction", // "needsAction" or "completed"
    val due: String? = null, // ISO string or human readable
    val listId: String,
    val priority: String = "NORMAL", // NORMAL, HIGH, URGENT
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)
