package com.masmuse.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.masmuse.app.data.AccountProfile
import com.masmuse.app.databinding.ItemProfileBinding

class ProfileAdapter(
    private val onOpen: (AccountProfile) -> Unit,
    private val onEdit: (AccountProfile) -> Unit,
    private val onDelete: (AccountProfile) -> Unit
) : ListAdapter<AccountProfile, ProfileAdapter.ViewHolder>(DIFF) {

    class ViewHolder(val binding: ItemProfileBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemProfileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        holder.binding.nameText.text = item.name
        holder.binding.deviceText.text = buildString {
            append(item.device.name)
            if (item.connectionMode != com.masmuse.app.data.ConnectionMode.NONE) {
                append(" • ").append(item.connectionMode.label)
                if (item.listenerPort in 1024..65535) append(" :").append(item.listenerPort)
            }
        }
        holder.binding.openButton.setOnClickListener { onOpen(item) }
        holder.binding.editButton.setOnClickListener { onEdit(item) }
        holder.binding.deleteButton.setOnClickListener { onDelete(item) }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<AccountProfile>() {
            override fun areItemsTheSame(oldItem: AccountProfile, newItem: AccountProfile) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: AccountProfile, newItem: AccountProfile) =
                oldItem == newItem
        }
    }
}
