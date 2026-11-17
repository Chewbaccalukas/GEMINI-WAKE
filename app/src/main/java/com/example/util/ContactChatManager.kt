package com.example.util

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Represents a saved device contact linked to a dedicated Gemini [com.example.data.model.ChatSession]
 * with a custom wake word, conversation history tracking, and pinned chat organization.
 */
data class ContactChatProfile(
    val id: String,
    val displayName: String,
    val contactUriString: String? = null,
    val chatId: Long = 0L,
    val customWakeWord: String,
    val isPinned: Boolean = false,
    val lastInteractionEpochMs: Long = System.currentTimeMillis()
)

/**
 * Resolved metadata from an Android system Contact Picker URI (`ActivityResultContracts.PickContact()`).
 * Uses the temporary read grant on the returned contact URI so zero `READ_CONTACTS` permission is required.
 */
data class PickedContactInfo(
    val contactKey: String,
    val displayName: String,
    val contactUriString: String
)

/**
 * Manages device contact selection via the zero-permission Android Contact Picker
 * (`ActivityResultContracts.PickContact()`) and an in-app saved contacts list linked to
 * contact-specific Gemini chat sessions.
 */
object ContactChatManager {

    private const val PREFS_NAME = "gemini_contact_chats_prefs"
    private const val KEY_SAVED_CONTACT_PROFILES = "saved_contact_profiles_json"

    private val _savedContacts = MutableStateFlow<List<ContactChatProfile>>(emptyList())
    val savedContacts: StateFlow<List<ContactChatProfile>> = _savedContacts.asStateFlow()

    @Volatile
    private var isInitialized = false

    fun ensureInitialized(context: Context) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _savedContacts.value = parseProfilesJson(prefs.getString(KEY_SAVED_CONTACT_PROFILES, null))
            isInitialized = true
        }
    }

    /**
     * Builds a clean default wake word for a contact (e.g., `"Hey Alice"` for `"Alice Johnson"`).
     */
    fun buildDefaultWakeWordForContact(displayName: String): String {
        val cleanName = displayName.trim()
        if (cleanName.isBlank()) return "Hey Contact"
        val firstToken = cleanName
            .split(Regex("\\s+"))
            .firstOrNull { it.isNotBlank() }
            ?.replace(Regex("[^A-Za-z0-9'-]"), "")
            ?.takeIf { it.isNotBlank() }
            ?: cleanName
        return "Hey $firstToken"
    }

    /**
     * Resolves a contact `Uri` returned by `ActivityResultContracts.PickContact()` using
     * `ContentResolver.query` with the temporary URI read permission granted by the picker.
     */
    fun resolvePickedContact(context: Context, contactUri: Uri): PickedContactInfo {
        var displayName = ""
        var lookupKey = ""
        var contactId = ""

        runCatching {
            val projection = arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.LOOKUP_KEY,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.DISPLAY_NAME
            )
            context.contentResolver.query(contactUri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
                    val lookupIdx = cursor.getColumnIndex(ContactsContract.Contacts.LOOKUP_KEY)
                    val primaryNameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                    val fallbackNameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)

                    if (idIdx >= 0) contactId = cursor.getString(idIdx).orEmpty()
                    if (lookupIdx >= 0) lookupKey = cursor.getString(lookupIdx).orEmpty()
                    if (primaryNameIdx >= 0) displayName = cursor.getString(primaryNameIdx).orEmpty()
                    if (displayName.isBlank() && fallbackNameIdx >= 0) {
                        displayName = cursor.getString(fallbackNameIdx).orEmpty()
                    }
                }
            }
        }

        if (displayName.isBlank()) {
            val queryName = runCatching { contactUri.getQueryParameter("name") }.getOrNull().orEmpty()
            val lastSeg = contactUri.lastPathSegment.orEmpty()
            displayName = when {
                queryName.isNotBlank() -> queryName.trim()
                lastSeg.isNotBlank() && !lastSeg.all { it.isDigit() } ->
                    lastSeg.replace('_', ' ').replace('-', ' ').trim()
                lastSeg.isNotBlank() -> "Contact #$lastSeg"
                else -> "Selected Contact"
            }
        }

        val resolvedKey = when {
            lookupKey.isNotBlank() -> "contact_$lookupKey"
            contactId.isNotBlank() -> "contact_$contactId"
            else -> "contact_${displayName.lowercase().replace(Regex("[^a-z0-9]+"), "_")}"
        }

        return PickedContactInfo(
            contactKey = resolvedKey,
            displayName = displayName.trim(),
            contactUriString = contactUri.toString()
        )
    }

    fun upsertContactProfile(
        context: Context,
        profile: ContactChatProfile
    ): ContactChatProfile {
        ensureInitialized(context)
        val current = _savedContacts.value.toMutableList()
        val existingIdx = current.indexOfFirst {
            it.id == profile.id ||
                (profile.chatId > 0L && it.chatId == profile.chatId) ||
                it.displayName.equals(profile.displayName, ignoreCase = true)
        }
        val merged = if (existingIdx >= 0) {
            val existing = current[existingIdx]
            existing.copy(
                displayName = profile.displayName.ifBlank { existing.displayName },
                contactUriString = profile.contactUriString ?: existing.contactUriString,
                chatId = if (profile.chatId > 0L) profile.chatId else existing.chatId,
                customWakeWord = profile.customWakeWord.ifBlank { existing.customWakeWord },
                isPinned = profile.isPinned,
                lastInteractionEpochMs = profile.lastInteractionEpochMs
            ).also { current[existingIdx] = it }
        } else {
            current.add(0, profile)
            profile
        }
        val sorted = sortProfilesWithPinnedFirst(current)
        _savedContacts.value = sorted
        persistProfiles(context, sorted)
        return merged
    }

    fun setContactPinned(
        context: Context,
        contactIdOrChatId: String,
        chatId: Long? = null,
        pinned: Boolean
    ) {
        ensureInitialized(context)
        val updated = _savedContacts.value.map { profile ->
            val matches = profile.id == contactIdOrChatId ||
                (chatId != null && chatId > 0L && profile.chatId == chatId)
            if (matches) {
                profile.copy(isPinned = pinned, lastInteractionEpochMs = System.currentTimeMillis())
            } else {
                profile
            }
        }
        val sorted = sortProfilesWithPinnedFirst(updated)
        _savedContacts.value = sorted
        persistProfiles(context, sorted)
    }

    fun removeContactProfile(
        context: Context,
        contactId: String
    ) {
        ensureInitialized(context)
        val filtered = _savedContacts.value.filterNot { it.id == contactId }
        _savedContacts.value = filtered
        persistProfiles(context, filtered)
    }

    fun clearAllForTesting(context: Context) {
        _savedContacts.value = emptyList()
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_SAVED_CONTACT_PROFILES)
            .apply()
        isInitialized = true
    }

    fun sortProfilesWithPinnedFirst(profiles: List<ContactChatProfile>): List<ContactChatProfile> {
        return profiles.sortedWith(
            compareByDescending<ContactChatProfile> { it.isPinned }
                .thenByDescending { it.lastInteractionEpochMs }
                .thenBy { it.displayName.lowercase() }
        )
    }

    private fun persistProfiles(context: Context, profiles: List<ContactChatProfile>) {
        val arr = JSONArray()
        for (p in profiles) {
            val obj = JSONObject().apply {
                put("id", p.id)
                put("displayName", p.displayName)
                put("contactUriString", p.contactUriString ?: "")
                put("chatId", p.chatId)
                put("customWakeWord", p.customWakeWord)
                put("isPinned", p.isPinned)
                put("lastInteractionEpochMs", p.lastInteractionEpochMs)
            }
            arr.put(obj)
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SAVED_CONTACT_PROFILES, arr.toString())
            .apply()
    }

    private fun parseProfilesJson(rawJson: String?): List<ContactChatProfile> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(rawJson)
            val result = mutableListOf<ContactChatProfile>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val displayName = obj.optString("displayName").trim()
                if (id.isBlank() || displayName.isBlank()) continue
                val uriStr = obj.optString("contactUriString").takeIf { it.isNotBlank() }
                val chatId = obj.optLong("chatId", 0L)
                val wakeWord = obj.optString("customWakeWord").ifBlank {
                    buildDefaultWakeWordForContact(displayName)
                }
                val isPinned = obj.optBoolean("isPinned", false)
                val lastTs = obj.optLong("lastInteractionEpochMs", System.currentTimeMillis())
                result.add(
                    ContactChatProfile(
                        id = id,
                        displayName = displayName,
                        contactUriString = uriStr,
                        chatId = chatId,
                        customWakeWord = wakeWord,
                        isPinned = isPinned,
                        lastInteractionEpochMs = lastTs
                    )
                )
            }
            sortProfilesWithPinnedFirst(result)
        }.getOrDefault(emptyList())
    }
}
