package dev.mate.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import dev.mate.commands.CommunicationPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PickableContact(
    val displayName: String,
    val phoneNumber: String,
    val isWhatsApp: Boolean
)

/** Reads Phone and WhatsApp contacts from Android ContactsContract when READ_CONTACTS is granted. */
internal object ContactPickerRepository {
    suspend fun suggestedNames(app: MateApp, query: String): List<String> {
        fun choices(contacts: List<PickableContact>): List<String> {
            val labels = contacts.map { it.displayName }
            return CommunicationPolicy.recipientChoices(query, labels, app.preferences.contactMatchThreshold.toDouble(),
                app.preferences.fuzzyEnabled).map(labels::get)
        }
        val whatsApp = choices(loadWhatsAppContacts(app))
        return whatsApp.ifEmpty { choices(loadPhoneContacts(app)) }
    }

    fun hasContactsPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    suspend fun loadPhoneContacts(context: Context): List<PickableContact> = withContext(Dispatchers.IO) {
        if (!hasContactsPermission(context)) return@withContext emptyList()
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<PickableContact>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && results.size < 400) {
                    val name = if (nameCol >= 0) cursor.getString(nameCol)?.trim().orEmpty() else ""
                    val num = if (numCol >= 0) cursor.getString(numCol)?.trim().orEmpty() else ""
                    if (num.isBlank()) continue
                    val key = "${name.lowercase()}:${CommunicationPolicy.normalizePhoneKey(num)}"
                    if (seen.add(key)) {
                        results += PickableContact(name.ifBlank { num }, num, isWhatsApp = false)
                    }
                }
            }
        }
        results
    }

    suspend fun loadWhatsAppContacts(context: Context): List<PickableContact> = withContext(Dispatchers.IO) {
        if (!hasContactsPermission(context)) return@withContext emptyList()
        val phoneByContactId = HashMap<Long, MutableList<Pair<String, String>>>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val id = if (idCol >= 0) cursor.getLong(idCol) else -1L
                    val name = if (nameCol >= 0) cursor.getString(nameCol)?.trim().orEmpty() else ""
                    val num = if (numCol >= 0) cursor.getString(numCol)?.trim().orEmpty() else ""
                    if (id >= 0 && num.isNotBlank()) {
                        phoneByContactId.getOrPut(id) { mutableListOf() }.add(name to num)
                    }
                }
            }
        }

        val seen = LinkedHashSet<String>()
        val whatsapp = mutableListOf<PickableContact>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.CONTACT_ID,
                    ContactsContract.Data.DISPLAY_NAME,
                    ContactsContract.Data.DATA1,
                    ContactsContract.Data.DATA3,
                    ContactsContract.RawContacts.ACCOUNT_TYPE
                ),
                "${ContactsContract.Data.MIMETYPE} = ? OR ${ContactsContract.RawContacts.ACCOUNT_TYPE} = ?",
                arrayOf("vnd.android.cursor.item/vnd.com.whatsapp.profile", "com.whatsapp"),
                "${ContactsContract.Data.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
                val nameCol = cursor.getColumnIndex(ContactsContract.Data.DISPLAY_NAME)
                val d1Col = cursor.getColumnIndex(ContactsContract.Data.DATA1)
                val d3Col = cursor.getColumnIndex(ContactsContract.Data.DATA3)
                while (cursor.moveToNext() && whatsapp.size < 400) {
                    val id = if (idCol >= 0) cursor.getLong(idCol) else -1L
                    val name = if (nameCol >= 0) cursor.getString(nameCol)?.trim().orEmpty() else ""
                    val d1 = if (d1Col >= 0) cursor.getString(d1Col)?.trim().orEmpty() else ""
                    val d3 = if (d3Col >= 0) cursor.getString(d3Col)?.trim().orEmpty() else ""
                    val linked = phoneByContactId[id]?.firstOrNull()
                    val jidDigits = d1.substringBefore('@').filter(Char::isDigit)
                    val phone = linked?.second?.takeIf { it.isNotBlank() }
                        ?: d3.replace(Regex("^(?:Message|Voice call|Video call)\\s+", RegexOption.IGNORE_CASE), "").trim().takeIf { it.any(Char::isDigit) }
                        ?: jidDigits.takeIf { it.length >= 7 }
                        ?: ""
                    val display = name.ifBlank { linked?.first.orEmpty() }.ifBlank { phone }
                    if (display.isBlank()) continue
                    val key = "${display.lowercase()}:${CommunicationPolicy.normalizePhoneKey(phone)}"
                    if (seen.add(key)) {
                        whatsapp += PickableContact(display, phone.ifBlank { display }, isWhatsApp = true)
                    }
                }
            }
        }

        // Fallback to phone contacts marked as selectable if WhatsApp sync account isn't exposed on this OEM
        if (whatsapp.isEmpty()) {
            return@withContext loadPhoneContacts(context).map { it.copy(isWhatsApp = true) }
        }
        whatsapp
    }

}
