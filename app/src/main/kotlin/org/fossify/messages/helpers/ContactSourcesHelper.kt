package org.fossify.messages.helpers

import android.content.Context
import android.provider.ContactsContract.RawContacts
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.getAllContactSources
import org.fossify.commons.extensions.getIntValue
import org.fossify.commons.extensions.getStringValueOrNull
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.queryCursor
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.models.SimpleContact
import org.fossify.commons.models.contacts.ContactSource

/**
 * Lets the user pick which address books (contact accounts) show up when picking a recipient.
 * The hidden sources are stored in the shared Fossify `ignoredContactSources` preference.
 */
class ContactSourcesHelper(private val context: Context) {

    fun getAllSources(): List<ContactSource> {
        if (!context.hasPermission(PERMISSION_READ_CONTACTS)) {
            return emptyList()
        }

        return context.getAllContactSources().distinctBy { it.getFullIdentifier() }
    }

    /**
     * Sources grouped into one entry per address book. Android can list the same account address under several
     * account types (e.g. Google plus an app that syncs into it), which would otherwise show up as duplicate rows.
     * Each group is sorted so its first source (Google first, then other synced accounts) gives the row its name.
     * Same approach as the Contacts app's "Contacts to display".
     */
    fun getSourceGroups(): List<List<ContactSource>> {
        return getAllSources()
            .groupBy { if (it.type == SMT_PRIVATE) SMT_PRIVATE else it.name }
            .values
            .map { group -> group.sortedBy { it.sortWeight() } }
            .sortedWith(compareBy({ it.first().sortWeight() }, { getGroupLabel(it).lowercase() }))
    }

    fun getGroupLabel(group: List<ContactSource>): String {
        val face = group.first()
        return face.publicName.ifEmpty { face.name }
    }

    /** A group counts as hidden only when every source in it is hidden. */
    fun isGroupHidden(group: List<ContactSource>, hidden: Set<String>) =
        group.all { hidden.contains(it.getFullIdentifier()) }

    /** Google first, then other synced accounts, then the phone, then SIM cards, then private contacts. */
    private fun ContactSource.sortWeight() = when {
        type == "com.google" -> WEIGHT_GOOGLE
        type == SMT_PRIVATE -> WEIGHT_PRIVATE
        type.startsWith("vnd.sec.contact.sim") -> WEIGHT_SIM
        type == "vnd.sec.contact.phone" || name.isEmpty() -> WEIGHT_PHONE
        else -> WEIGHT_OTHER
    }

    private companion object {
        const val WEIGHT_GOOGLE = 0
        const val WEIGHT_OTHER = 1
        const val WEIGHT_PHONE = 2
        const val WEIGHT_SIM = 3
        const val WEIGHT_PRIVATE = 4
    }

    // the stored set defaults to a "." placeholder, which isn't a real source
    fun getHiddenSources(): Set<String> = context.baseConfig.ignoredContactSources.filter { it != "." }.toSet()

    fun setHiddenSources(hidden: Set<String>) {
        context.baseConfig.ignoredContactSources = HashSet(hidden)
    }

    fun arePrivateContactsHidden() = getHiddenSources().contains(SMT_PRIVATE)

    /**
     * Keeps only device contacts that have at least one raw contact in a shown address book.
     * Call it from a background thread.
     */
    fun filterDeviceContacts(contacts: ArrayList<SimpleContact>): ArrayList<SimpleContact> {
        val hidden = getHiddenSources()
        if (hidden.isEmpty() || !context.hasPermission(PERMISSION_READ_CONTACTS)) {
            return contacts
        }

        val shownContactIds = HashSet<Int>()
        val projection = arrayOf(
            RawContacts.CONTACT_ID,
            RawContacts.ACCOUNT_NAME,
            RawContacts.ACCOUNT_TYPE
        )

        val selection = "${RawContacts.DELETED} = 0"
        context.queryCursor(RawContacts.CONTENT_URI, projection, selection, null, null, true) { cursor ->
            val name = cursor.getStringValueOrNull(RawContacts.ACCOUNT_NAME) ?: ""
            val type = cursor.getStringValueOrNull(RawContacts.ACCOUNT_TYPE) ?: ""
            if (!hidden.contains("$name:$type")) {
                shownContactIds.add(cursor.getIntValue(RawContacts.CONTACT_ID))
            }
        }

        return contacts.filter { shownContactIds.contains(it.contactId) }.toCollection(ArrayList())
    }

    fun filterPrivateContacts(contacts: ArrayList<SimpleContact>): ArrayList<SimpleContact> {
        return if (arePrivateContactsHidden()) ArrayList() else contacts
    }
}
