package com.praxis.orbit.retrieval

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.Locale

data class PhoneContactHit(
    val contactId: Long,
    val displayName: String,
    val phoneNumber: String
)

/**
 * Category B zero-duplication ContactsContract lookup.
 * Strips possessives and conversational filler ("Find Rahul's phone number" -> "rahul")
 * and searches both DISPLAY_NAME and NUMBER.
 */
object PhoneContactFinder {

    private val fillerWordRegex = Regex(
        """\b(?:please|can|could|you|what|whats|is|are|the|my|his|her|their|find|show|get|search|look\s+up|call|dial|message|text|contact|phone|mobile|cell|number|no|of|for|to)\b""",
        RegexOption.IGNORE_CASE
    )

    fun extractContactKeyword(rawQuery: String): String {
        return rawQuery.lowercase(Locale.ROOT)
            .replace(Regex("""'s\b"""), "")
            .replace(fillerWordRegex, " ")
            .replace(Regex("""[^a-z0-9+\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun searchContacts(
        context: Context,
        rawQuery: String,
        limit: Int = 10
    ): List<PhoneContactHit> {
        val hasRead = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasRead) return emptyList()

        val keyword = extractContactKeyword(rawQuery)

        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = if (keyword.isNotBlank()) {
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
        } else {
            null
        }
        val args = if (keyword.isNotBlank()) arrayOf("%$keyword%", "%$keyword%") else null

        val hits = mutableListOf<PhoneContactHit>()
        try {
            context.contentResolver.query(
                uri,
                projection,
                selection,
                args,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && hits.size < limit) {
                    val id = cursor.getLong(0)
                    val name = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                    val number = cursor.getString(2)?.takeIf { it.isNotBlank() } ?: continue
                    hits += PhoneContactHit(id, name, number)
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return hits.distinctBy { "${it.displayName}:${it.phoneNumber}" }
    }
}
