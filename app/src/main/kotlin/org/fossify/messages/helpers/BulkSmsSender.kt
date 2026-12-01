package org.fossify.messages.helpers

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Telephony.Sms
import org.fossify.messages.extensions.config
import org.fossify.messages.extensions.messagingUtils
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.thread

data class BulkSmsRecipient(val name: String, val number: String)

enum class BulkSmsStatus {
    QUEUED,
    SENDING,
    SENT,
    FAILED,

    /** Handed to the radio, but no sent/failed report arrived before the timeout. */
    UNCONFIRMED,
    CANCELLED,
}

/**
 * Sends one SMS to each recipient individually (never as a group MMS), one at a time.
 *
 * Each message waits for the radio's sent/failed report (or a timeout) and then a fixed pause
 * before the next one goes out, so a batch doesn't burst through carrier rate limits.
 * The job lives outside any activity, so it keeps going if the screen is rotated or left.
 */
@Suppress("TooManyFunctions")
object BulkSmsSender {
    const val MAX_RECIPIENTS = 50
    const val DELAY_BETWEEN_MESSAGES_MS = 3_000L
    private const val SENT_REPORT_TIMEOUT_MS = 30_000L
    private const val POLL_INTERVAL_MS = 250L

    fun interface Listener {
        fun onBulkSmsUpdate()
    }

    @Volatile
    var isRunning = false
        private set

    var recipients: List<BulkSmsRecipient> = emptyList()
        private set

    var text: String = ""
        private set

    private val statuses = ArrayList<BulkSmsStatus>()
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var cancelRequested = false

    fun hasBatch() = recipients.isNotEmpty()

    fun getStatuses(): List<BulkSmsStatus> = synchronized(statuses) { statuses.toList() }

    fun addListener(listener: Listener) = listeners.add(listener)

    fun removeListener(listener: Listener) = listeners.remove(listener)

    /** Starts a new batch. Returns false if a batch is already running. */
    fun start(
        context: Context,
        recipients: List<BulkSmsRecipient>,
        text: String,
        subId: Int
    ): Boolean {
        if (isRunning || recipients.isEmpty() || text.isEmpty()) {
            return false
        }

        this.recipients = recipients.take(MAX_RECIPIENTS)
        this.text = text
        synchronized(statuses) {
            statuses.clear()
            statuses.addAll(List(this.recipients.size) { BulkSmsStatus.QUEUED })
        }
        run(context.applicationContext, this.recipients.indices.toList(), subId)
        return true
    }

    /** Sends again to every recipient whose message failed or was cancelled. */
    fun retryFailed(context: Context, subId: Int): Boolean {
        if (isRunning) {
            return false
        }

        val indices = synchronized(statuses) {
            statuses.indices.filter {
                statuses[it] == BulkSmsStatus.FAILED || statuses[it] == BulkSmsStatus.CANCELLED
            }.onEach { statuses[it] = BulkSmsStatus.QUEUED }
        }
        if (indices.isEmpty()) {
            return false
        }

        run(context.applicationContext, indices, subId)
        return true
    }

    fun cancel() {
        cancelRequested = true
    }

    /** Forgets a finished batch so the compose screen starts fresh. */
    fun clear() {
        if (isRunning) {
            return
        }
        recipients = emptyList()
        text = ""
        synchronized(statuses) { statuses.clear() }
    }

    private fun run(context: Context, indices: List<Int>, subId: Int) {
        isRunning = true
        cancelRequested = false
        notifyListeners()

        thread(name = "BulkSmsSender") {
            try {
                val requireDeliveryReport = context.config.enableDeliveryReports
                indices.forEachIndexed { position, index ->
                    if (position > 0) {
                        sleepUnlessCancelled(DELAY_BETWEEN_MESSAGES_MS)
                    }

                    if (cancelRequested) {
                        setStatus(index, BulkSmsStatus.CANCELLED)
                        return@forEachIndexed
                    }

                    setStatus(index, BulkSmsStatus.SENDING)
                    val status = try {
                        val messageUri = context.messagingUtils.sendSingleSmsMessage(
                            text = text,
                            address = recipients[index].number,
                            subId = subId,
                            requireDeliveryReport = requireDeliveryReport
                        )
                        waitForSentReport(context, messageUri)
                    } catch (_: Exception) {
                        BulkSmsStatus.FAILED
                    }
                    setStatus(index, status)
                }
            } finally {
                isRunning = false
                refreshMessages()
                refreshConversations()
                notifyListeners()
            }
        }
    }

    private fun waitForSentReport(context: Context, messageUri: Uri): BulkSmsStatus {
        val deadline = System.currentTimeMillis() + SENT_REPORT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            when (getMessageType(context, messageUri)) {
                Sms.MESSAGE_TYPE_SENT -> return BulkSmsStatus.SENT
                Sms.MESSAGE_TYPE_FAILED -> return BulkSmsStatus.FAILED
            }
            Thread.sleep(POLL_INTERVAL_MS)
        }
        return BulkSmsStatus.UNCONFIRMED
    }

    private fun getMessageType(context: Context, messageUri: Uri): Int? {
        return try {
            context.contentResolver.query(messageUri, arrayOf(Sms.TYPE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) else null
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun sleepUnlessCancelled(millis: Long) {
        val end = System.currentTimeMillis() + millis
        while (!cancelRequested && System.currentTimeMillis() < end) {
            Thread.sleep(POLL_INTERVAL_MS)
        }
    }

    private fun setStatus(index: Int, status: BulkSmsStatus) {
        synchronized(statuses) {
            if (index in statuses.indices) {
                statuses[index] = status
            }
        }
        notifyListeners()
    }

    private fun notifyListeners() {
        mainHandler.post {
            listeners.forEach { it.onBulkSmsUpdate() }
        }
    }
}
