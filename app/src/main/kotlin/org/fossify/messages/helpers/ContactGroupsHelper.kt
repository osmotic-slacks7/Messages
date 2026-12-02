package org.fossify.messages.helpers

import android.content.Context
import android.util.Log
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Groups

/**
 * A contact group from the phone's address book (e.g. "Family"), with one number per member.
 * Groups with the same title in different accounts are merged.
 */
data class ContactGroup(
    val title: String,
    val members: List<Member>,
) {
    data class Member(val name: String, val number: String)
}

class ContactGroupsHelper(private val context: Context) {
    companion object {
        private const val TAG = "ContactGroupsHelper"
    }

    /** Returns the groups that have at least one member with a phone number, sorted by title. */
    fun getContactGroups(): List<ContactGroup> {
        val groupTitles = getGroupTitles()
        if (groupTitles.isEmpty()) return emptyList()

        val contactIdsByTitle = getMemberContactIds(groupTitles)
        val numbersByContact = getBestNumbers(contactIdsByTitle.values.flatten().toSet())

        return contactIdsByTitle.mapNotNull { (title, contactIds) ->
            val members = contactIds.mapNotNull { numbersByContact[it] }
                .distinctBy { it.number }
                .sortedBy { it.name.lowercase() }
            if (members.isEmpty()) null else ContactGroup(title, members)
        }.sortedBy { it.title.lowercase() }
    }

    private fun getGroupTitles(): Map<Long, String> {
        val titles = HashMap<Long, String>()
        val projection = arrayOf(Groups._ID, Groups.TITLE)
        val selection = "${Groups.DELETED} = 0"
        try {
            context.contentResolver.query(Groups.CONTENT_URI, projection, selection, null, null)?.use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow(Groups._ID)
                val titleIndex = cursor.getColumnIndexOrThrow(Groups.TITLE)
                while (cursor.moveToNext()) {
                    val title = cursor.getString(titleIndex)?.trim().orEmpty()
                    if (title.isNotEmpty()) {
                        titles[cursor.getLong(idIndex)] = title
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read contact groups", e)
        }
        return titles
    }

    private fun getMemberContactIds(groupTitles: Map<Long, String>): Map<String, Set<Long>> {
        val result = LinkedHashMap<String, MutableSet<Long>>()
        val projection = arrayOf(Data.CONTACT_ID, GroupMembership.GROUP_ROW_ID)
        val selection = "${Data.MIMETYPE} = ?"
        val selectionArgs = arrayOf(GroupMembership.CONTENT_ITEM_TYPE)
        try {
            context.contentResolver.query(Data.CONTENT_URI, projection, selection, selectionArgs, null)?.use { cursor ->
                val contactIndex = cursor.getColumnIndexOrThrow(Data.CONTACT_ID)
                val groupIndex = cursor.getColumnIndexOrThrow(GroupMembership.GROUP_ROW_ID)
                while (cursor.moveToNext()) {
                    val title = groupTitles[cursor.getLong(groupIndex)] ?: continue
                    result.getOrPut(title) { HashSet() }.add(cursor.getLong(contactIndex))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read contact groups", e)
        }
        return result
    }

    /** Picks one number per contact: the default number, else a mobile number, else the first one. */
    private fun getBestNumbers(contactIds: Set<Long>): Map<Long, ContactGroup.Member> {
        if (contactIds.isEmpty()) return emptyMap()

        data class Candidate(val name: String, val number: String, val rank: Int)

        val best = HashMap<Long, Candidate>()
        val projection = arrayOf(
            Phone.CONTACT_ID,
            Phone.DISPLAY_NAME,
            Phone.NUMBER,
            Phone.NORMALIZED_NUMBER,
            Phone.TYPE,
            Phone.IS_SUPER_PRIMARY,
            Phone.IS_PRIMARY,
        )
        try {
            context.contentResolver.query(Phone.CONTENT_URI, projection, null, null, null)?.use { cursor ->
                val contactIndex = cursor.getColumnIndexOrThrow(Phone.CONTACT_ID)
                val nameIndex = cursor.getColumnIndexOrThrow(Phone.DISPLAY_NAME)
                val numberIndex = cursor.getColumnIndexOrThrow(Phone.NUMBER)
                val normalizedIndex = cursor.getColumnIndexOrThrow(Phone.NORMALIZED_NUMBER)
                val typeIndex = cursor.getColumnIndexOrThrow(Phone.TYPE)
                val superPrimaryIndex = cursor.getColumnIndexOrThrow(Phone.IS_SUPER_PRIMARY)
                val primaryIndex = cursor.getColumnIndexOrThrow(Phone.IS_PRIMARY)
                while (cursor.moveToNext()) {
                    val contactId = cursor.getLong(contactIndex)
                    if (contactId !in contactIds) continue

                    val number = cursor.getString(normalizedIndex)?.takeIf { it.isNotBlank() }
                        ?: cursor.getString(numberIndex)?.takeIf { it.isNotBlank() }
                        ?: continue
                    val rank = when {
                        cursor.getInt(superPrimaryIndex) != 0 -> 0
                        cursor.getInt(primaryIndex) != 0 -> 1
                        cursor.getInt(typeIndex) == Phone.TYPE_MOBILE -> 2
                        else -> 3
                    }
                    val current = best[contactId]
                    if (current == null || rank < current.rank) {
                        val name = cursor.getString(nameIndex)?.takeIf { it.isNotBlank() } ?: number
                        best[contactId] = Candidate(name, number, rank)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read contact groups", e)
        }
        return best.mapValues { ContactGroup.Member(it.value.name, it.value.number) }
    }
}
