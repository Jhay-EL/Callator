package com.callator.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Locale

data class ContactItem(
    val id: String,
    val name: String,
    val phoneNumber: String,
    val typeLabel: String,
    val isStarred: Boolean = false,
    val contactId: Long = 0L,
    val lookupKey: String? = null,
    val photoUri: String? = null,
    val photoThumbnailUri: String? = null,
)

data class MyProfileInfo(
    val displayName: String? = null,
    val photoUri: String? = null,
)

data class ContactLabeledValue(
    val value: String,
    val typeLabel: String,
)

data class ContactDetailsData(
    val phones: List<ContactLabeledValue> = emptyList(),
    val emails: List<ContactLabeledValue> = emptyList(),
    val addresses: List<ContactLabeledValue> = emptyList(),
    val events: List<ContactLabeledValue> = emptyList(),
    val groups: List<String> = emptyList(),
    val organization: String? = null,
    val note: String? = null,
)

class ContactsRepository(private val context: Context) {

    fun loadContacts(): List<ContactItem> {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return emptyList()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone._ID,
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
            ContactsContract.CommonDataKinds.Phone.STARRED,
            ContactsContract.CommonDataKinds.Phone.PHOTO_URI,
            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
        )

        val seen = HashSet<String>()
        val results = mutableListOf<ContactItem>()

        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC",
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone._ID)
            val contactIdIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
            val lookupKeyIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY)
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
            val labelIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
            val starredIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.STARRED)
            val photoUriIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_URI)
            val thumbUriIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)

            while (cursor.moveToNext()) {
                val number = if (numberIdx >= 0) cursor.getString(numberIdx).orEmpty().trim() else ""
                if (number.isEmpty()) continue

                val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                val displayName = name.ifEmpty { number }
                val normalized = number.filter { it.isDigit() || (it == '+') }
                val dedupKey = "$displayName|$normalized"
                if (!seen.add(dedupKey)) continue

                val typeInt = if (typeIdx >= 0) cursor.getInt(typeIdx) else ContactsContract.CommonDataKinds.Phone.TYPE_OTHER
                val customLabel = if (labelIdx >= 0) cursor.getString(labelIdx) else null
                val typeLabel = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                    context.resources,
                    typeInt,
                    customLabel,
                ).toString()

                val id = if (idIdx >= 0) cursor.getString(idIdx) ?: dedupKey else dedupKey
                val contactId = if (contactIdIdx >= 0) cursor.getLong(contactIdIdx) else 0L
                val lookupKey = if (lookupKeyIdx >= 0) cursor.getString(lookupKeyIdx) else null
                val isStarred = (starredIdx >= 0) && (cursor.getInt(starredIdx) != 0)
                val photoUri = if (photoUriIdx >= 0) cursor.getString(photoUriIdx)?.takeIf { it.isNotBlank() } else null
                val thumbUri = if (thumbUriIdx >= 0) cursor.getString(thumbUriIdx)?.takeIf { it.isNotBlank() } else null
                results.add(
                    ContactItem(
                        id = id,
                        name = displayName,
                        phoneNumber = number,
                        typeLabel = typeLabel,
                        isStarred = isStarred,
                        contactId = contactId,
                        lookupKey = lookupKey,
                        photoUri = photoUri,
                        photoThumbnailUri = thumbUri,
                    ),
                )
            }
        }
        return results
    }

    fun loadMyProfile(): MyProfileInfo? {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return null

        return runCatching {
            context.contentResolver.query(
                ContactsContract.Profile.CONTENT_URI,
                arrayOf(
                    ContactsContract.Profile.DISPLAY_NAME,
                    ContactsContract.Profile.PHOTO_URI,
                    ContactsContract.Profile.PHOTO_THUMBNAIL_URI,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val nameIdx = cursor.getColumnIndex(ContactsContract.Profile.DISPLAY_NAME)
                val photoIdx = cursor.getColumnIndex(ContactsContract.Profile.PHOTO_URI)
                val thumbIdx = cursor.getColumnIndex(ContactsContract.Profile.PHOTO_THUMBNAIL_URI)
                val displayName = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim()?.takeIf { it.isNotEmpty() } else null
                val photoUri = (if (photoIdx >= 0) cursor.getString(photoIdx) else null)
                    ?.takeIf { it.isNotBlank() }
                    ?: (if (thumbIdx >= 0) cursor.getString(thumbIdx) else null)?.takeIf { it.isNotBlank() }
                if ((displayName == null) && (photoUri == null)) null else MyProfileInfo(displayName, photoUri)
            }
        }.getOrNull()
    }

    fun getContactLookupUri(contact: ContactItem): Uri? {
        if (contact.contactId <= 0L) return null
        return if (!contact.lookupKey.isNullOrBlank()) {
            ContactsContract.Contacts.getLookupUri(contact.contactId, contact.lookupKey)
        } else {
            Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, contact.contactId.toString())
        }
    }

    fun loadContactDetails(
        contact: ContactItem,
        fallbackEntries: List<ContactItem> = emptyList(),
    ): ContactDetailsData {
        val phones = mutableListOf<ContactLabeledValue>()
        val seenNumbers = HashSet<String>()
        fun addPhone(number: String, typeLabel: String) {
            val clean = number.trim()
            if (clean.isEmpty()) return
            val key = clean.filter { it.isDigit() || (it == '+') }.ifEmpty { clean }
            if (seenNumbers.add(key)) {
                phones.add(ContactLabeledValue(value = clean, typeLabel = typeLabel))
            }
        }
        fun addContactPhone(item: ContactItem) {
            addPhone(item.phoneNumber, item.typeLabel)
        }

        addContactPhone(contact)
        fallbackEntries.forEach(::addContactPhone)

        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission || (contact.contactId <= 0L)) {
            return ContactDetailsData(phones = phones)
        }

        val emails = mutableListOf<ContactLabeledValue>()
        val seenEmails = HashSet<String>()
        val addresses = mutableListOf<ContactLabeledValue>()
        val seenAddresses = HashSet<String>()
        val events = mutableListOf<ContactLabeledValue>()
        val seenEvents = HashSet<String>()
        val groupIds = LinkedHashSet<Long>()
        var organization: String? = null
        var note: String? = null

        val projection = arrayOf(
            ContactsContract.Data.MIMETYPE,
            ContactsContract.Data.DATA1,
            ContactsContract.Data.DATA2,
            ContactsContract.Data.DATA3,
            ContactsContract.Data.DATA4,
        )
        runCatching {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                projection,
                "${ContactsContract.Data.CONTACT_ID} = ?",
                arrayOf(contact.contactId.toString()),
                null,
            )?.use { cursor ->
                val mimeIdx = cursor.getColumnIndex(ContactsContract.Data.MIMETYPE)
                val data1Idx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
                val data2Idx = cursor.getColumnIndex(ContactsContract.Data.DATA2)
                val data3Idx = cursor.getColumnIndex(ContactsContract.Data.DATA3)
                val data4Idx = cursor.getColumnIndex(ContactsContract.Data.DATA4)

                while (cursor.moveToNext()) {
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                    val data1 = if (data1Idx >= 0) cursor.getString(data1Idx)?.trim().orEmpty() else ""
                    val data2 = if ((data2Idx >= 0) && !cursor.isNull(data2Idx)) cursor.getInt(data2Idx) else 0
                    val data3 = if (data3Idx >= 0) cursor.getString(data3Idx)?.trim() else null
                    val data4 = if (data4Idx >= 0) cursor.getString(data4Idx)?.trim() else null

                    when (mime) {
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> {
                            val label = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                                context.resources,
                                data2,
                                data3,
                            ).toString()
                            addPhone(data1, label)
                        }

                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> {
                            if (data1.isNotEmpty() && seenEmails.add(data1.lowercase())) {
                                val label = ContactsContract.CommonDataKinds.Email.getTypeLabel(
                                    context.resources,
                                    data2,
                                    data3,
                                ).toString()
                                emails.add(ContactLabeledValue(value = data1, typeLabel = label))
                            }
                        }

                        ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> {
                            if (data1.isNotEmpty() && seenAddresses.add(data1)) {
                                val label = ContactsContract.CommonDataKinds.StructuredPostal.getTypeLabel(
                                    context.resources,
                                    data2,
                                    data3,
                                ).toString()
                                addresses.add(ContactLabeledValue(value = data1, typeLabel = label))
                            }
                        }

                        ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE -> {
                            if (data1.isNotEmpty() && seenEvents.add("$data2|$data1")) {
                                val typeRes = ContactsContract.CommonDataKinds.Event.getTypeResource(data2)
                                val label = if ((data2 == ContactsContract.CommonDataKinds.Event.TYPE_CUSTOM) &&
                                    !data3.isNullOrBlank()
                                ) {
                                    data3
                                } else {
                                    context.getString(typeRes)
                                }
                                events.add(
                                    ContactLabeledValue(
                                        value = formatContactEventDate(data1),
                                        typeLabel = label,
                                    ),
                                )
                            }
                        }

                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                            if (organization == null) {
                                val parts = listOfNotNull(
                                    data4?.takeIf { it.isNotBlank() },
                                    data1.takeIf { it.isNotBlank() },
                                )
                                if (parts.isNotEmpty()) {
                                    organization = parts.joinToString(" · ")
                                }
                            }
                        }

                        ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> {
                            if ((note == null) && data1.isNotEmpty()) {
                                note = data1
                            }
                        }

                        ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE -> {
                            data1.toLongOrNull()?.let { groupIds.add(it) }
                        }
                    }
                }
            }
        }

        val groups = if (groupIds.isNotEmpty()) {
            loadGroupTitles(groupIds)
        } else {
            emptyList()
        }

        return ContactDetailsData(
            phones = phones,
            emails = emails,
            addresses = addresses,
            events = events,
            groups = groups,
            organization = organization,
            note = note,
        )
    }

    private fun loadGroupTitles(groupIds: Set<Long>): List<String> {
        if (groupIds.isEmpty()) return emptyList()
        val placeholders = groupIds.joinToString(",") { "?" }
        val args = groupIds.map { it.toString() }.toTypedArray()
        val titles = LinkedHashSet<String>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.Groups.CONTENT_URI,
                arrayOf(ContactsContract.Groups.TITLE, ContactsContract.Groups.SYSTEM_ID),
                "${ContactsContract.Groups._ID} IN ($placeholders)",
                args,
                null,
            )?.use { cursor ->
                val titleIdx = cursor.getColumnIndex(ContactsContract.Groups.TITLE)
                val systemIdIdx = cursor.getColumnIndex(ContactsContract.Groups.SYSTEM_ID)
                while (cursor.moveToNext()) {
                    val rawTitle = if (titleIdx >= 0) cursor.getString(titleIdx)?.trim().orEmpty() else ""
                    val systemId = if (systemIdIdx >= 0) cursor.getString(systemIdIdx)?.trim() else null
                    val display = when {
                        rawTitle.equals("My Contacts", ignoreCase = true) ||
                            (systemId == "Contacts") -> null
                        rawTitle.equals("ICE", ignoreCase = true) -> "Emergency contacts"
                        rawTitle.isNotEmpty() -> rawTitle
                        else -> null
                    }
                    display?.let { titles.add(it) }
                }
            }
        }
        return titles.toList()
    }

    private companion object {
        fun formatContactEventDate(raw: String): String {
            val patterns = listOf("yyyy-MM-dd", "--MM-dd", "yyyyMMdd")
            for (pattern in patterns) {
                val parsed = runCatching {
                    SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }.parse(raw)
                }.getOrNull()
                if (parsed != null) {
                    return if (pattern == "--MM-dd") {
                        SimpleDateFormat("MMM d", Locale.getDefault()).format(parsed)
                    } else {
                        SimpleDateFormat("EEE, MMM d, yyyy", Locale.getDefault()).format(parsed)
                    }
                }
            }
            return raw
        }
    }
}
