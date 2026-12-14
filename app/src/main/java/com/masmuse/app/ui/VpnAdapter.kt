package com.masmuse.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.masmuse.app.databinding.ItemOvpnBinding
import java.io.File

class VpnAdapter(
    private val onOpen: (File) -> Unit,
    private val onShare: (File) -> Unit,
    private val onDelete: (File) -> Unit
) : ListAdapter<File, VpnAdapter.ViewHolder>(DIFF) {

    class ViewHolder(val binding: ItemOvpnBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemOvpnBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val file = getItem(position)
        holder.binding.nameText.text = file.name
        holder.binding.sizeText.text = "${(file.length() / 1024).coerceAtLeast(1)} KB"
        holder.binding.openButton.setOnClickListener { onOpen(file) }
        holder.binding.shareButton.setOnClickListener { onShare(file) }
        holder.binding.deleteButton.setOnClickListener { onDelete(file) }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<File>() {
            override fun areItemsTheSame(oldItem: File, newItem: File) = oldItem.absolutePath == newItem.absolutePath
            override fun areContentsTheSame(oldItem: File, newItem: File) =
                oldItem.absolutePath == newItem.absolutePath && oldItem.length() == newItem.length()
        }
    }
}
