package org.fossify.messages.adapters

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.messages.R
import org.fossify.messages.databinding.ItemBulkRecipientBinding
import org.fossify.messages.helpers.BulkSmsRecipient
import org.fossify.messages.helpers.BulkSmsStatus

/**
 * Lists bulk SMS recipients. In picking mode ([statuses] is null) each row has a checkbox;
 * in sending mode each row shows that recipient's delivery status instead.
 */
class BulkRecipientsAdapter(
    private val textColor: Int,
    private val primaryColor: Int,
    private val onToggle: (BulkSmsRecipient) -> Unit
) : RecyclerView.Adapter<BulkRecipientsAdapter.ViewHolder>() {

    private var recipients: List<BulkSmsRecipient> = emptyList()
    private var selected: Set<String> = emptySet()
    private var statuses: List<BulkSmsStatus>? = null

    @SuppressLint("NotifyDataSetChanged")
    fun showPicker(recipients: List<BulkSmsRecipient>, selectedNumbers: Set<String>) {
        this.recipients = recipients
        this.selected = selectedNumbers
        this.statuses = null
        notifyDataSetChanged()
    }

    @SuppressLint("NotifyDataSetChanged")
    fun showProgress(recipients: List<BulkSmsRecipient>, statuses: List<BulkSmsStatus>) {
        this.recipients = recipients
        this.statuses = statuses
        notifyDataSetChanged()
    }

    override fun getItemCount() = recipients.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemBulkRecipientBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(recipients[position], statuses?.getOrNull(position))
    }

    inner class ViewHolder(private val binding: ItemBulkRecipientBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(recipient: BulkSmsRecipient, status: BulkSmsStatus?) {
            val isPicking = statuses == null
            binding.apply {
                bulkRecipientName.text = recipient.name.ifEmpty { recipient.number }
                bulkRecipientName.setTextColor(textColor)
                bulkRecipientNumber.text = recipient.number
                bulkRecipientNumber.setTextColor(textColor)
                bulkRecipientNumber.beVisibleIf(recipient.name.isNotEmpty())

                bulkRecipientCheckbox.beVisibleIf(isPicking)
                bulkRecipientCheckbox.buttonTintList = ColorStateList.valueOf(primaryColor)
                bulkRecipientCheckbox.isChecked = recipient.number in selected

                bulkRecipientStatus.beVisibleIf(!isPicking)
                if (status != null) {
                    bulkRecipientStatus.setText(getStatusText(status))
                    bulkRecipientStatus.setTextColor(
                        when (status) {
                            BulkSmsStatus.FAILED -> root.context.getColor(org.fossify.commons.R.color.md_red_500)
                            BulkSmsStatus.SENDING -> primaryColor
                            else -> textColor
                        }
                    )
                }

                root.isClickable = isPicking
                root.setOnClickListener {
                    if (statuses == null) {
                        onToggle(recipient)
                    }
                }
            }
        }
    }

    private fun getStatusText(status: BulkSmsStatus) = when (status) {
        BulkSmsStatus.QUEUED -> R.string.bulk_sms_status_queued
        BulkSmsStatus.SENDING -> R.string.bulk_sms_status_sending
        BulkSmsStatus.SENT -> R.string.bulk_sms_status_sent
        BulkSmsStatus.FAILED -> R.string.bulk_sms_status_failed
        BulkSmsStatus.UNCONFIRMED -> R.string.bulk_sms_status_unconfirmed
        BulkSmsStatus.CANCELLED -> R.string.bulk_sms_status_cancelled
    }
}
