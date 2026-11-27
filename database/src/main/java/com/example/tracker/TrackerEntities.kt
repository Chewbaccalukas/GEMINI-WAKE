package com.example.tracker

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter

enum class TrackerValueType(val displayLabel: String) {
    NUMBER("Number"),
    CURRENCY("Currency"),
    DURATION("Duration"),
    BOOLEAN("Yes / No"),
    TEXT("Text");

    companion object {
        fun fromName(raw: String?): TrackerValueType {
            if (raw.isNullOrBlank()) return NUMBER
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: NUMBER
        }
    }
}

enum class TrackerSource(val displayLabel: String) {
    VOICE("Voice"),
    CHAT("Chat"),
    TIMER("Timer"),
    IMAGE_SCAN("Image Scan"),
    DOC_IMPORT("Doc Import");

    companion object {
        fun fromName(raw: String?): TrackerSource {
            if (raw.isNullOrBlank()) return VOICE
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: VOICE
        }
    }
}

enum class ScheduledTaskCategory(val displayLabel: String, val defaultPromptPrefix: String) {
    ALARM("Alarm", "Set an alarm for "),
    TIMER("Timer", "Start a countdown timer for "),
    REMINDER("Reminder", "Remind me to "),
    MEETING("Meeting", "Schedule a meeting: "),
    SCHEDULE("Schedule", "Add to my schedule: "),
    NOTE("Note", "Capture quick tracker note: ");

    companion object {
        fun fromName(raw: String?): ScheduledTaskCategory {
            if (raw.isNullOrBlank()) return REMINDER
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: REMINDER
        }
    }
}

enum class TrackedAssetType(val displayLabel: String) {
    PRODUCT_UPC("Product UPC"),
    SERVICE("Service"),
    COUPON("Coupon"),
    SUBSCRIPTION("Subscription");

    companion object {
        fun fromName(raw: String?): TrackedAssetType {
            if (raw.isNullOrBlank()) return PRODUCT_UPC
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: PRODUCT_UPC
        }
    }
}

@Entity(
    tableName = "tracker_definitions",
    indices = [
        Index(value = ["name"]),
        Index(value = ["customWakeTrigger"])
    ]
)
data class TrackerDefinitionEntity(
    @PrimaryKey(autoGenerate = true)
    val trackerId: Long = 0L,
    val name: String,
    val unit: String = "",
    val valueType: TrackerValueType = TrackerValueType.NUMBER,
    val targetGoal: Double? = null,
    val customWakeTrigger: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "tracker_entries",
    indices = [
        Index(value = ["trackerId"]),
        Index(value = ["recordedAt"]),
        Index(value = ["source"])
    ]
)
data class TrackerEntryEntity(
    @PrimaryKey(autoGenerate = true)
    val entryId: Long = 0L,
    val trackerId: Long,
    val numericValue: Double? = null,
    val textValue: String = "",
    val source: TrackerSource = TrackerSource.VOICE,
    val notes: String = "",
    val recordedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "scheduled_tasks",
    indices = [
        Index(value = ["category"]),
        Index(value = ["triggerAtEpochMs"]),
        Index(value = ["isCompleted"])
    ]
)
data class ScheduledTaskEntity(
    @PrimaryKey(autoGenerate = true)
    val taskId: Long = 0L,
    val title: String,
    val category: ScheduledTaskCategory = ScheduledTaskCategory.REMINDER,
    val triggerAtEpochMs: Long,
    val recurrenceRule: String = "",
    val isCritical: Boolean = false,
    val isCompleted: Boolean = false
)

@Entity(
    tableName = "tracked_asset_records",
    indices = [
        Index(value = ["assetType"]),
        Index(value = ["upcCode"]),
        Index(value = ["renewalOrExpiryEpochMs"])
    ]
)
data class TrackedAssetRecordEntity(
    @PrimaryKey(autoGenerate = true)
    val recordId: Long = 0L,
    val assetType: TrackedAssetType,
    val title: String,
    val upcCode: String = "",
    val amountOrDiscount: String = "",
    val renewalOrExpiryEpochMs: Long? = null,
    val metadataJson: String = "{}"
)

class TrackerTypeConverters {
    @TypeConverter
    fun fromValueType(value: TrackerValueType): String = value.name

    @TypeConverter
    fun toValueType(raw: String?): TrackerValueType = TrackerValueType.fromName(raw)

    @TypeConverter
    fun fromTrackerSource(value: TrackerSource): String = value.name

    @TypeConverter
    fun toTrackerSource(raw: String?): TrackerSource = TrackerSource.fromName(raw)

    @TypeConverter
    fun fromTaskCategory(value: ScheduledTaskCategory): String = value.name

    @TypeConverter
    fun toTaskCategory(raw: String?): ScheduledTaskCategory = ScheduledTaskCategory.fromName(raw)

    @TypeConverter
    fun fromAssetType(value: TrackedAssetType): String = value.name

    @TypeConverter
    fun toAssetType(raw: String?): TrackedAssetType = TrackedAssetType.fromName(raw)
}
