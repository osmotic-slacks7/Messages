package org.fossify.messages.helpers

import android.content.Context
import android.database.Cursor
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Groups
import org.fossify.commons.extensions.getIntValue
import org.fossify.commons.extensions.getLongValue
import org.fossify.commons.extensions.queryCursor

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
    private companion object {
        const val RANK_SUPER_PRIMARY = 0
        const val RANK_PRIMARY = 1
        const val RANK_MOBILE = 2
        const val RANK_OTHER = 3
    }

    private data class Candidate(val member: ContactGroup.Member, val rank: Int)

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

    /** Groups from address books hidden in the contact sources setting are left out. */
    private fun getGroupTitles(): Map<Long, String> {
        val titles = HashMap<Long, String>()
        val hiddenSources = ContactSourcesHelper(context).getHiddenSources()
        val projection = arrayOf(Groups._ID, Groups.TITLE, Groups.ACCOUNT_NAME, Groups.ACCOUNT_TYPE)
        context.queryCursor(Groups.CONTENT_URI, projection, "${Groups.DELETED} = 0") { cursor ->
            val title = cursor.getStringOrNull(Groups.TITLE)?.trim().orEmpty()
            val accountName = cursor.getStringOrNull(Groups.ACCOUNT_NAME).orEmpty()
            val accountType = cursor.getStringOrNull(Groups.ACCOUNT_TYPE).orEmpty()
            val source = "$accountName:$accountType"
            if (title.isNotEmpty() && source !in hiddenSources) {
                titles[cursor.getLongValue(Groups._ID)] = title
            }
        }
        return titles
    }

    private fun getMemberContactIds(groupTitles: Map<Long, String>): Map<String, Set<Long>> {
        val result = LinkedHashMap<String, MutableSet<Long>>()
        val projection = arrayOf(Data.CONTACT_ID, GroupMembership.GROUP_ROW_ID)
        val selection = "${Data.MIMETYPE} = ?"
        val selectionArgs = arrayOf(GroupMembership.CONTENT_ITEM_TYPE)
        context.queryCursor(Data.CONTENT_URI, projection, selection, selectionArgs) { cursor ->
            val title = groupTitles[cursor.getLongValue(GroupMembership.GROUP_ROW_ID)]
            if (title != null) {
                result.getOrPut(title) { HashSet() }.add(cursor.getLongValue(Data.CONTACT_ID))
            }
        }
        return result
    }

    /** Picks one number per contact: the default number, else a mobile number, else the first one. */
    private fun getBestNumbers(contactIds: Set<Long>): Map<Long, ContactGroup.Member> {
        if (contactIds.isEmpty()) return emptyMap()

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
        context.queryCursor(Phone.CONTENT_URI, projection) { cursor ->
            val contactId = cursor.getLongValue(Phone.CONTACT_ID)
            val candidate = if (contactId in contactIds) readCandidate(cursor) else null
            val current = best[contactId]
            if (candidate != null && (current == null || candidate.rank < current.rank)) {
                best[contactId] = candidate
            }
        }
        return best.mapValues { it.value.member }
    }

    private fun readCandidate(cursor: Cursor): Candidate? {
        val number = cursor.getStringOrNull(Phone.NORMALIZED_NUMBER)?.takeIf { it.isNotBlank() }
            ?: cursor.getStringOrNull(Phone.NUMBER)?.takeIf { it.isNotBlank() }
            ?: return null
        val name = cursor.getStringOrNull(Phone.DISPLAY_NAME)?.takeIf { it.isNotBlank() } ?: number
        return Candidate(ContactGroup.Member(name, number), rankOf(cursor))
    }

    private fun rankOf(cursor: Cursor): Int = when {
        cursor.getIntValue(Phone.IS_SUPER_PRIMARY) != 0 -> RANK_SUPER_PRIMARY
        cursor.getIntValue(Phone.IS_PRIMARY) != 0 -> RANK_PRIMARY
        cursor.getIntValue(Phone.TYPE) == Phone.TYPE_MOBILE -> RANK_MOBILE
        else -> RANK_OTHER
    }
}

private fun Cursor.getStringOrNull(column: String): String? {
    val index = getColumnIndex(column)
    return if (index == -1 || isNull(index)) null else getString(index)
}
