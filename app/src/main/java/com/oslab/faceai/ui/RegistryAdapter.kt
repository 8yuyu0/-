package com.oslab.faceai.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.oslab.faceai.databinding.ItemFaceTemplateBinding
import com.oslab.faceai.model.FaceTemplate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RegistryAdapter(
    private val onDelete: (FaceTemplate) -> Unit
) : RecyclerView.Adapter<RegistryAdapter.Holder>() {

    private val items = mutableListOf<FaceTemplate>()
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

    fun submitList(newItems: List<FaceTemplate>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemFaceTemplateBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.binding.tvItemName.text = item.name
        holder.binding.tvItemMeta.text =
            "ID=${item.id} | 维度=${item.embedding.size} | 样本数=${item.sampleCount} | ${timeFormat.format(Date(item.registeredAtMs))}"
        holder.binding.btnDeleteItem.setOnClickListener { onDelete(item) }
    }

    override fun getItemCount(): Int = items.size

    class Holder(val binding: ItemFaceTemplateBinding) : RecyclerView.ViewHolder(binding.root)
}
