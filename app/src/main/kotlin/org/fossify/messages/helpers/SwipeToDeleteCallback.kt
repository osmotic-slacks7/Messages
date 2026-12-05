package org.fossify.messages.helpers

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.applyColorFilter

/**
 * Lets the user swipe a row left or right to delete it. Draws a red background with a
 * delete icon behind the row while it is being swiped.
 */
class SwipeToDeleteCallback(
    context: Context,
    private val canSwipe: (position: Int) -> Boolean,
    private val onSwiped: (position: Int) -> Unit,
) : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {

    private val background = ColorDrawable(DELETE_BACKGROUND_COLOR)
    private val icon = ContextCompat.getDrawable(context, org.fossify.commons.R.drawable.ic_delete_vector)
        ?.mutate()
        ?.apply { applyColorFilter(Color.WHITE) }
    private val iconMargin = (context.resources.displayMetrics.density * ICON_MARGIN_DP).toInt()

    override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
        val position = viewHolder.bindingAdapterPosition
        if (position == RecyclerView.NO_POSITION || !canSwipe(position)) {
            return 0
        }
        return super.getSwipeDirs(recyclerView, viewHolder)
    }

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder,
    ) = false

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
        val position = viewHolder.bindingAdapterPosition
        if (position != RecyclerView.NO_POSITION) {
            onSwiped(position)
        }
    }

    // require a deliberate swipe so scrolling doesn't delete messages by accident
    override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder) = SWIPE_THRESHOLD

    override fun onChildDraw(
        c: Canvas,
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        dX: Float,
        dY: Float,
        actionState: Int,
        isCurrentlyActive: Boolean,
    ) {
        val itemView = viewHolder.itemView
        if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && dX != 0f) {
            if (dX > 0) {
                background.setBounds(itemView.left, itemView.top, itemView.left + dX.toInt(), itemView.bottom)
            } else {
                background.setBounds(itemView.right + dX.toInt(), itemView.top, itemView.right, itemView.bottom)
            }
            background.draw(c)

            icon?.let {
                val iconSize = minOf(it.intrinsicWidth, itemView.height - iconMargin)
                val top = itemView.top + (itemView.height - iconSize) / 2
                val left = if (dX > 0) {
                    itemView.left + iconMargin
                } else {
                    itemView.right - iconMargin - iconSize
                }
                it.setBounds(left, top, left + iconSize, top + iconSize)
                c.save()
                c.clipRect(background.bounds)
                it.draw(c)
                c.restore()
            }
        }
        super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
    }

    companion object {
        private const val DELETE_BACKGROUND_COLOR = 0xFFD32F2F.toInt()
        private const val ICON_MARGIN_DP = 24
        private const val SWIPE_THRESHOLD = 0.5f
    }
}
