package com.aryanmaheshwari.taskmanager.ui.adapter

import android.graphics.Paint
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.aryanmaheshwari.taskmanager.R
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItem
import com.aryanmaheshwari.taskmanager.databinding.ItemSubtaskBinding
import com.aryanmaheshwari.taskmanager.utils.ViewInteractionAnimator

/**
 * RecyclerView adapter for interactive subtasks inside [AddEditTaskActivity].
 * Works seamlessly with both Room-backed subtasks (existing tasks) and
 * in-memory draft subtasks (new tasks / AI Refine).
 */
class SubtaskAdapter(
    private val onToggle: (ChecklistItem, Boolean) -> Unit,
    private val onDelete: (ChecklistItem) -> Unit
) : ListAdapter<ChecklistItem, SubtaskAdapter.SubtaskViewHolder>(DIFF_CALLBACK) {

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<ChecklistItem>() {
            override fun areItemsTheSame(oldItem: ChecklistItem, newItem: ChecklistItem): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: ChecklistItem, newItem: ChecklistItem): Boolean =
                oldItem.text == newItem.text &&
                    oldItem.isChecked == newItem.isChecked &&
                    oldItem.position == newItem.position
        }
    }

    inner class SubtaskViewHolder(
        private val binding: ItemSubtaskBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ChecklistItem) {
            val ctx = binding.root.context

            binding.tvSubtaskText.text = item.text
            applyCheckedStyling(item.isChecked)

            // Detach listener before syncing checked state to avoid recycled-ViewHolder callbacks
            binding.cbSubtask.setOnCheckedChangeListener(null)
            binding.cbSubtask.isChecked = item.isChecked
            binding.cbSubtask.contentDescription = if (item.isChecked) {
                "Mark ${item.text} incomplete"
            } else {
                "Mark ${item.text} complete"
            }

            binding.cbSubtask.setOnCheckedChangeListener { buttonView, isChecked ->
                applyCheckedStyling(isChecked)
                if (isChecked) {
                    ViewInteractionAnimator.animateCheckboxToggle(buttonView) {}
                }
                onToggle(item, isChecked)
            }

            binding.tvSubtaskText.setOnClickListener {
                binding.cbSubtask.toggle()
            }

            binding.btnDeleteSubtask.setOnClickListener {
                onDelete(item)
            }

            // Ensure accessible subtle tint on delete button
            binding.btnDeleteSubtask.imageTintList = ContextCompat.getColorStateList(ctx, R.color.text_disabled)
        }

        private fun applyCheckedStyling(isChecked: Boolean) {
            val ctx = binding.root.context
            if (isChecked) {
                binding.tvSubtaskText.paintFlags =
                    binding.tvSubtaskText.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                binding.tvSubtaskText.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                binding.tvSubtaskText.alpha = 0.72f
            } else {
                binding.tvSubtaskText.paintFlags =
                    binding.tvSubtaskText.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                binding.tvSubtaskText.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                binding.tvSubtaskText.alpha = 1.0f
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SubtaskViewHolder {
        val binding = ItemSubtaskBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return SubtaskViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SubtaskViewHolder, position: Int) {
        holder.bind(getItem(position))
    }
}
