package org.fossify.messages.activities

import android.annotation.SuppressLint
import android.os.Bundle
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.SmsMessage
import android.view.WindowManager
import android.widget.Toast
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getMyContactsCursor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.hideKeyboard
import org.fossify.commons.extensions.normalizeString
import org.fossify.commons.extensions.onTextChangeListener
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.extensions.value
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.commons.helpers.PERMISSION_READ_CONTACTS
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.SimpleContact
import org.fossify.messages.R
import org.fossify.messages.adapters.BulkRecipientsAdapter
import org.fossify.messages.databinding.ActivityBulkSmsBinding
import org.fossify.messages.extensions.removeDiacriticsIfNeeded
import org.fossify.messages.helpers.BulkSmsRecipient
import org.fossify.messages.helpers.BulkSmsSender
import org.fossify.messages.helpers.BulkSmsStatus
import org.fossify.messages.helpers.ContactSourcesHelper
import org.fossify.messages.messaging.isShortCodeWithLetters
import kotlin.math.ceil

/** Sends the same SMS to up to [BulkSmsSender.MAX_RECIPIENTS] people, each as a separate message. */
@Suppress("TooManyFunctions")
class BulkSmsActivity : SimpleActivity(), BulkSmsSender.Listener {

    private val binding by viewBinding(ActivityBulkSmsBinding::inflate)

    /** Every number we can offer: one row per contact phone number, plus numbers typed in. */
    private var allRecipients = ArrayList<BulkSmsRecipient>()

    /** Selected recipients keyed by number, in the order they were picked. */
    private val selected = LinkedHashMap<String, BulkSmsRecipient>()

    private lateinit var pickerAdapter: BulkRecipientsAdapter
    private lateinit var progressAdapter: BulkRecipientsAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        updateTextColors(binding.bulkSmsHolder)

        setupEdgeToEdge(padBottomImeAndSystem = listOf(binding.bulkSmsHolder))
        setupMaterialScrollListener(
            scrollingView = binding.bulkContactsList,
            topAppBar = binding.bulkSmsAppbar
        )

        val textColor = getProperTextColor()
        val primaryColor = getProperPrimaryColor()
        pickerAdapter = BulkRecipientsAdapter(textColor, primaryColor, ::toggleRecipient)
        progressAdapter = BulkRecipientsAdapter(textColor, primaryColor) {}
        binding.bulkContactsList.adapter = pickerAdapter
        binding.bulkProgressList.adapter = progressAdapter

        setupCompose()
        setupProgressButtons()

        handlePermission(PERMISSION_READ_CONTACTS) {
            fetchContacts()
        }
    }

    override fun onResume() {
        super.onResume()
        setupTopAppBar(binding.bulkSmsAppbar, NavigationIcon.Arrow)
        BulkSmsSender.addListener(this)
        onBulkSmsUpdate()
    }

    override fun onPause() {
        super.onPause()
        BulkSmsSender.removeListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        // a finished batch is forgotten once the screen is closed; a running one keeps going
        if (isFinishing && !BulkSmsSender.isRunning) {
            BulkSmsSender.clear()
        }
    }

    private fun setupCompose() {
        binding.bulkAddNumber.applyColorFilter(getProperTextColor())
        binding.bulkSend.applyColorFilter(getProperTextColor())

        binding.bulkSearch.onTextChangeListener { search ->
            binding.bulkAddNumber.beVisibleIf(looksLikeNumber(search))
            showFilteredRecipients()
        }

        binding.bulkAddNumber.setOnClickListener {
            addTypedNumber()
        }

        binding.bulkMessage.onTextChangeListener { text ->
            val length = SmsMessage.calculateLength(removeDiacriticsIfNeeded(text), false)
            @SuppressLint("SetTextI18n")
            binding.bulkMessageCounter.text = "${length[2]}/${length[0]}"
            updateSendButton()
        }

        binding.bulkSend.setOnClickListener {
            confirmAndSend()
        }

        updateSelectedCount()
        updateSendButton()
    }

    private fun setupProgressButtons() {
        binding.bulkCancelOrDone.setTextColor(getProperPrimaryColor())
        binding.bulkRetryFailed.setTextColor(getProperPrimaryColor())

        binding.bulkCancelOrDone.setOnClickListener {
            if (BulkSmsSender.isRunning) {
                BulkSmsSender.cancel()
            } else {
                BulkSmsSender.clear()
                finish()
            }
        }

        binding.bulkRetryFailed.setOnClickListener {
            BulkSmsSender.retryFailed(this, getSubscriptionId())
        }
    }

    private fun fetchContacts() {
        val privateCursor = getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
        ensureBackgroundThread {
            val sourcesHelper = ContactSourcesHelper(this)
            val privateContacts = sourcesHelper.filterPrivateContacts(
                MyContactsContentProvider.getSimpleContacts(this, privateCursor)
            )
            SimpleContactsHelper(this).getAvailableContacts(false) { contacts ->
                val all = sourcesHelper.filterDeviceContacts(contacts)
                all.addAll(privateContacts)
                all.sort()

                val recipients = ArrayList<BulkSmsRecipient>()
                val seen = HashSet<String>()
                all.forEach { contact ->
                    contact.phoneNumbers.forEach { phoneNumber ->
                        val number = phoneNumber.normalizedNumber
                        if (number.isNotEmpty() && seen.add(number)) {
                            recipients.add(BulkSmsRecipient(contact.name, number))
                        }
                    }
                }

                runOnUiThread {
                    // keep any numbers typed in before the contacts finished loading
                    val typed = allRecipients.filter { it.name.isEmpty() && it.number !in seen }
                    allRecipients = ArrayList(typed + recipients)
                    showFilteredRecipients()
                }
            }
        }
    }

    private fun showFilteredRecipients() {
        val filtered = currentPickerItems()
        val hasContactsPermission = hasPermission(PERMISSION_READ_CONTACTS)
        binding.bulkContactsPlaceholder.beVisibleIf(filtered.isEmpty())
        binding.bulkContactsPlaceholder.setText(
            if (hasContactsPermission) {
                R.string.bulk_sms_no_contacts
            } else {
                org.fossify.commons.R.string.no_access_to_contacts
            }
        )
        pickerAdapter.showPicker(filtered, selected.keys)
    }

    private fun toggleRecipient(recipient: BulkSmsRecipient) {
        if (selected.containsKey(recipient.number)) {
            selected.remove(recipient.number)
        } else {
            if (selected.size >= BulkSmsSender.MAX_RECIPIENTS) {
                toast(getString(R.string.bulk_sms_limit_reached, BulkSmsSender.MAX_RECIPIENTS))
                return
            }
            selected[recipient.number] = recipient
        }

        showFilteredRecipients()
        updateSelectedCount()
        updateSendButton()
    }

    private fun currentPickerItems(): List<BulkSmsRecipient> {
        val search = binding.bulkSearch.value
        if (search.isEmpty()) {
            return allRecipients
        }

        val normalizedSearch = search.normalizeString()
        return allRecipients.filter {
            it.number.contains(search, true) ||
                it.name.contains(search, true) ||
                it.name.normalizeString().contains(normalizedSearch, true)
        }
    }

    private fun addTypedNumber() {
        val number = binding.bulkSearch.value.trim()
        if (isShortCodeWithLetters(number) || !looksLikeNumber(number)) {
            toast(R.string.invalid_short_code, length = Toast.LENGTH_LONG)
            return
        }

        val normalized = PhoneNumberUtils.normalizeNumber(number).ifEmpty { number }
        val recipient = allRecipients.firstOrNull {
            it.number == normalized || PhoneNumberUtils.compare(it.number, normalized)
        } ?: BulkSmsRecipient("", normalized).also { allRecipients.add(0, it) }

        binding.bulkSearch.setText("")
        if (!selected.containsKey(recipient.number)) {
            toggleRecipient(recipient)
        }
    }

    private fun looksLikeNumber(text: String): Boolean {
        val digits = text.count { it.isDigit() }
        return digits >= MIN_NUMBER_DIGITS && text.all { it.isDigit() || it in "+-() " }
    }

    private fun updateSelectedCount() {
        binding.bulkSelectedCount.text = getString(
            R.string.bulk_sms_selected_count,
            selected.size,
            BulkSmsSender.MAX_RECIPIENTS
        )
    }

    private fun updateSendButton() {
        val canSend = selected.isNotEmpty() && binding.bulkMessage.value.isNotBlank()
        binding.bulkSend.isEnabled = canSend
        binding.bulkSend.isClickable = canSend
        binding.bulkSend.alpha = if (canSend) ENABLED_ALPHA else DISABLED_ALPHA
    }

    private fun confirmAndSend() {
        val recipients = selected.values.toList()
        val text = removeDiacriticsIfNeeded(binding.bulkMessage.value)
        if (recipients.isEmpty() || text.isBlank()) {
            return
        }

        hideKeyboard()
        val perMessageMs = BulkSmsSender.DELAY_BETWEEN_MESSAGES_MS + ESTIMATED_SEND_TIME_MS
        val minutes = ceil(recipients.size * perMessageMs / MS_PER_MINUTE).toInt().coerceAtLeast(1)
        val message = resources.getQuantityString(
            R.plurals.bulk_sms_confirmation, recipients.size, recipients.size, minutes
        )

        ConfirmationDialog(
            activity = this,
            message = message,
            positive = R.string.bulk_sms_send,
            negative = org.fossify.commons.R.string.cancel
        ) {
            if (BulkSmsSender.start(this, recipients, text, getSubscriptionId())) {
                binding.bulkMessage.setText("")
                selected.clear()
                updateSelectedCount()
            } else {
                toast(R.string.bulk_sms_already_running)
            }
        }
    }

    private fun getSubscriptionId() = SmsManager.getDefaultSmsSubscriptionId()

    override fun onBulkSmsUpdate() {
        val showProgress = BulkSmsSender.hasBatch()
        binding.bulkComposeHolder.beVisibleIf(!showProgress)
        binding.bulkProgressHolder.beVisibleIf(showProgress)
        if (!showProgress) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            return
        }

        val isRunning = BulkSmsSender.isRunning
        if (isRunning) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        val recipients = BulkSmsSender.recipients
        val statuses = BulkSmsSender.getStatuses()
        val total = recipients.size
        val sent = statuses.count { it == BulkSmsStatus.SENT }
        val failed = statuses.count { it == BulkSmsStatus.FAILED }
        val unconfirmed = statuses.count { it == BulkSmsStatus.UNCONFIRMED }
        val cancelled = statuses.count { it == BulkSmsStatus.CANCELLED }
        val done = sent + failed + unconfirmed + cancelled

        binding.bulkProgressBar.max = total
        binding.bulkProgressBar.progress = done
        binding.bulkProgressMessage.text = BulkSmsSender.text
        binding.bulkProgressSummary.text = if (isRunning) {
            getString(R.string.bulk_sms_progress_running, done, total, failed)
        } else {
            getString(
                R.string.bulk_sms_progress_finished,
                sent, total, failed, unconfirmed + cancelled
            )
        }

        progressAdapter.showProgress(recipients, statuses)
        val sendingIndex = statuses.indexOf(BulkSmsStatus.SENDING)
        if (sendingIndex != -1) {
            binding.bulkProgressList.scrollToPosition(sendingIndex)
        }

        binding.bulkCancelOrDone.setText(
            if (isRunning) org.fossify.commons.R.string.cancel else R.string.bulk_sms_done
        )
        binding.bulkRetryFailed.beVisibleIf(!isRunning && (failed + cancelled) > 0)
    }

    companion object {
        private const val MIN_NUMBER_DIGITS = 3
        private const val ENABLED_ALPHA = 0.9f
        private const val DISABLED_ALPHA = 0.4f
        private const val ESTIMATED_SEND_TIME_MS = 2_000L
        private const val MS_PER_MINUTE = 60_000.0
    }
}
