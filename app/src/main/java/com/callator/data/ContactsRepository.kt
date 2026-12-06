package com.callator.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

data class ContactItem(
    val id: String,
    val name: String,
    val phoneNumber: String,
    val typeLabel: String
)

class ContactsRepository(private val context: Context) {

    fun loadContacts(): List<ContactItem> {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return emptyList()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone._ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL
        )

        val seen = HashSet<String>()
        val results = mutableListOf<ContactItem>()

        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone._ID)
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
            val labelIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)

            while (cursor.moveToNext()) {
                val number = if (numberIdx >= 0) cursor.getString(numberIdx).orEmpty().trim() else ""
                if (number.isEmpty()) continue

                val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                val displayName = name.ifEmpty { number }
                val normalized = number.filter { it.isDigit() || it == '+' }
                val dedupKey = "$displayName|$normalized"
                if (!seen.add(dedupKey)) continue

                val typeInt = if (typeIdx >= 0) cursor.getInt(typeIdx) else ContactsContract.CommonDataKinds.Phone.TYPE_OTHER
                val customLabel = if (labelIdx >= 0) cursor.getString(labelIdx) else null
                val typeLabel = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                    context.resources,
                    typeInt,
                    customLabel
                ).toString()

                val id = if (idIdx >= 0) cursor.getString(idIdx) ?: dedupKey else dedupKey
                results.add(
                    ContactItem(
                        id = id,
                        name = displayName,
                        phoneNumber = number,
                        typeLabel = typeLabel
                    )
                )
            }
        }
        return results
    }
}
