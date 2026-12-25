package com.example.slingerviewer

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** 局の一覧。タップで選局、長押しで編集/削除。 */
class ChannelAdapter(
    private val items: List<Channel>,
    private val note: (Channel) -> String,
    private val onClick: (Channel) -> Unit,
    private val onLongClick: (Int, Channel) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.textName)
        val digits: TextView = view.findViewById(R.id.textDigits)
        val now: TextView = view.findViewById(R.id.textNow)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false)
        return Holder(v)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val c = items[position]
        holder.name.text = c.name
        holder.digits.text = c.digits
        holder.now.text = note(c)
        holder.now.visibility = if (holder.now.text.isEmpty()) View.GONE else View.VISIBLE
        holder.itemView.setOnClickListener { onClick(c) }
        holder.itemView.setOnLongClickListener {
            onLongClick(holder.bindingAdapterPosition, c)
            true
        }
    }

    override fun getItemCount(): Int = items.size
}
