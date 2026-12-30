package com.cl0udly.deepseekagent.ui

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.cl0udly.deepseekagent.R

enum class ChatRole {
    USER,
    ASSISTANT,
    ERROR
}

data class ChatMessage(
    val role: ChatRole,
    val content: String
)

class ChatAdapter : RecyclerView.Adapter<ChatAdapter.MessageViewHolder>() {

    private val items = mutableListOf<ChatMessage>()

    fun submit(newItems: List<ChatMessage>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_message, parent, false)
        return MessageViewHolder(view)
    }

    override fun onBindViewHolder(holder: MessageViewHolder, position: Int) {
        holder.bind(items[position])
    }

    class MessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {

        private val rowRoot: LinearLayout = itemView.findViewById(R.id.rowRoot)
        private val bubble: LinearLayout = itemView.findViewById(R.id.bubble)
        private val tvRole: TextView = itemView.findViewById(R.id.tvRole)
        private val tvBody: TextView = itemView.findViewById(R.id.tvBody)

        fun bind(message: ChatMessage) {
            val context = itemView.context
            val density = context.resources.displayMetrics.density
            fun dp(value: Int): Int = (value * density + 0.5f).toInt()

            when (message.role) {
                ChatRole.USER -> {
                    rowRoot.setPaddingRelative(dp(56), dp(4), 0, dp(4))
                    bubble.setBackgroundResource(R.drawable.bg_user_bubble)
                    tvRole.text = context.getString(R.string.role_user)
                    tvRole.setTextColor(context.getColor(R.color.user_role_text))
                    tvBody.setTextColor(context.getColor(R.color.user_text))
                }
                ChatRole.ASSISTANT -> {
                    rowRoot.setPaddingRelative(0, dp(4), dp(36), dp(4))
                    bubble.setBackgroundResource(R.drawable.bg_agent_bubble)
                    tvRole.text = context.getString(R.string.role_agent)
                    tvRole.setTextColor(context.getColor(R.color.primary))
                    tvBody.setTextColor(context.getColor(R.color.agent_text))
                }
                ChatRole.ERROR -> {
                    rowRoot.setPaddingRelative(0, dp(4), dp(24), dp(4))
                    bubble.setBackgroundResource(R.drawable.bg_error_bubble)
                    tvRole.text = context.getString(R.string.role_error)
                    tvRole.setTextColor(context.getColor(R.color.error))
                    tvBody.setTextColor(context.getColor(R.color.error_text))
                }
            }

            val pending = message.content == PENDING_TEXT
            tvBody.text = if (pending) context.getString(R.string.agent_thinking) else message.content
            tvBody.setTypeface(null, if (pending) Typeface.ITALIC else Typeface.NORMAL)
        }
    }

    companion object {
        const val PENDING_TEXT = "__PENDING__"
    }
}
