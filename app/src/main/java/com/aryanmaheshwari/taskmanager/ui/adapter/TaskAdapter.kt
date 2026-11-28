package com.aryanmaheshwari.taskmanager.ui.adapter

import android.content.res.ColorStateList
import android.graphics.Paint
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.aryanmaheshwari.taskmanager.R
import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.databinding.ItemEmptyActiveHintBinding
import com.aryanmaheshwari.taskmanager.databinding.ItemTaskBinding
import com.aryanmaheshwari.taskmanager.databinding.ItemTaskSectionHeaderBinding
import com.aryanmaheshwari.taskmanager.ui.viewmodel.TaskListItem
import com.aryanmaheshwari.taskmanager.utils.DueDateBucket
import com.aryanmaheshwari.taskmanager.utils.TaskDateClassifier
import com.aryanmaheshwari.taskmanager.utils.TaskFilterEngine
import com.aryanmaheshwari.taskmanager.utils.ViewInteractionAnimator
import com.aryanmaheshwari.taskmanager.utils.setCardFeedback
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TaskAdapter(
    private val onEdit: (Task) -> Unit,
    private val onToggleComplete: (Task) -> Unit,
    private val onToggleCompletedSection: () -> Unit
) : ListAdapter<TaskListItem, RecyclerView.ViewHolder>(DIFF_CALLBACK) {

    init {
        setHasStableIds(true)
    }

    companion object {
        const val VIEW_TYPE_HEADER = 0
        const val VIEW_TYPE_EMPTY_HINT = 1
        const val VIEW_TYPE_TASK = 2

        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<TaskListItem>() {
            override fun areItemsTheSame(oldItem: TaskListItem, newItem: TaskListItem): Boolean =
                oldItem.stableId == newItem.stableId

            override fun areContentsTheSame(oldItem: TaskListItem, newItem: TaskListItem): Boolean =
                oldItem == newItem
        }
    }

    override fun getItemId(position: Int): Long = getItem(position).stableId

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is TaskListItem.SectionHeader -> VIEW_TYPE_HEADER
        is TaskListItem.EmptyActiveHint -> VIEW_TYPE_EMPTY_HINT
        is TaskListItem.TaskRow -> VIEW_TYPE_TASK
    }

    fun getTaskAt(position: Int): Task? {
        if (position < 0 || position >= itemCount) return null
        return (getItem(position) as? TaskListItem.TaskRow)?.task
    }

    inner class SectionHeaderViewHolder(
        val binding: ItemTaskSectionHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: TaskListItem.SectionHeader) {
            val context = binding.root.context
            binding.tvSectionTitle.text = item.title
            binding.tvSectionCount.text = item.count.toString()

            if (item.isUrgentAccent) {
                val errorColor = ContextCompat.getColor(context, R.color.error)
                val errorContainer = ContextCompat.getColor(context, R.color.error_container)
                binding.tvSectionTitle.setTextColor(errorColor)
                binding.tvSectionCount.setTextColor(errorColor)
                binding.tvSectionCount.backgroundTintList = ColorStateList.valueOf(errorContainer)
            } else {
                binding.tvSectionTitle.setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                binding.tvSectionCount.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                binding.tvSectionCount.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.surface_variant)
                )
            }

            if (item.isCompletedSection) {
                binding.ivExpandChevron.visibility = View.VISIBLE
                binding.ivExpandChevron.rotation = if (item.isExpanded) 90f else 0f
                binding.root.isClickable = true
                binding.root.isFocusable = true
                binding.root.contentDescription = if (item.isExpanded) {
                    "Collapse completed tasks, ${item.count} items"
                } else {
                    "Expand completed tasks, ${item.count} items"
                }
                binding.root.setOnClickListener { onToggleCompletedSection() }
            } else {
                binding.ivExpandChevron.visibility = View.GONE
                binding.root.isClickable = false
                binding.root.isFocusable = false
                binding.root.contentDescription = "${item.title}, ${item.count} items"
                binding.root.setOnClickListener(null)
            }
        }
    }

    inner class EmptyActiveHintViewHolder(
        val binding: ItemEmptyActiveHintBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: TaskListItem.EmptyActiveHint) {
            binding.tvEmptyActiveMessage.text = item.message
        }
    }

    inner class TaskViewHolder(
        val binding: ItemTaskBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.root.setCardFeedback()
        }

        fun bind(row: TaskListItem.TaskRow) {
            val task = row.task
            val progress = row.subtaskProgress
            val context = binding.root.context

            binding.tvTitle.text = task.title

            // Resolve unified metadata (V3 columns + legacy description fallback)
            val meta = TaskFilterEngine.resolveMetadata(task)
            binding.tvDescription.text = meta.cleanDescription
            binding.tvDescription.visibility =
                if (meta.cleanDescription.isNotBlank()) View.VISIBLE else View.GONE

            // Completed timestamp
            if (task.isCompleted && task.completedAt != null) {
                binding.tvCompletedAt.text = formatCompletedTimestamp(task.completedAt)
                binding.tvCompletedAt.visibility = View.VISIBLE
            } else {
                binding.tvCompletedAt.visibility = View.GONE
            }

            // Checkbox (detach listener BEFORE syncing checked state to avoid RecyclerView recycling bugs)
            binding.cbComplete.setOnCheckedChangeListener(null)
            binding.cbComplete.isChecked = task.isCompleted
            binding.cbComplete.buttonTintList = ColorStateList.valueOf(
                ContextCompat.getColor(
                    context,
                    if (task.isCompleted) R.color.success else R.color.primary
                )
            )
            binding.cbComplete.contentDescription = if (task.isCompleted) {
                "Restore ${task.title}"
            } else {
                "Complete ${task.title}"
            }
            binding.cbComplete.setOnCheckedChangeListener { buttonView, isChecked ->
                if (isChecked) {
                    ViewInteractionAnimator.animateCheckboxToggle(buttonView) {}
                }
                val currentPos = bindingAdapterPosition
                val currentTask = if (currentPos != RecyclerView.NO_POSITION) {
                    getTaskAt(currentPos)
                } else {
                    task
                }
                if (currentTask != null && currentTask.isCompleted != isChecked) {
                    onToggleComplete(currentTask)
                }
            }

            // Completed vs Active visual differentiation
            if (task.isCompleted) {
                binding.tvTitle.paintFlags =
                    binding.tvTitle.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                binding.tvTitle.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                binding.layoutTaskContent.alpha = 0.72f
            } else {
                binding.tvTitle.paintFlags =
                    binding.tvTitle.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                binding.tvTitle.setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                binding.layoutTaskContent.alpha = 1.0f
            }

            var hasTags = false

            val priorityLabel = TaskPriority.toLabel(meta.priority)
            binding.tvPriorityBadge.text = priorityLabel
            binding.tvPriorityBadge.visibility = View.VISIBLE
            when (meta.priority) {
                TaskPriority.URGENT, TaskPriority.HIGH -> {
                    binding.tvPriorityBadge.setTextColor(ContextCompat.getColor(context, R.color.error))
                    binding.tvPriorityBadge.backgroundTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(context, R.color.error_container)
                    )
                }
                TaskPriority.MEDIUM -> {
                    binding.tvPriorityBadge.setTextColor(ContextCompat.getColor(context, R.color.warning))
                    binding.tvPriorityBadge.backgroundTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(context, R.color.warning_container)
                    )
                }
                else -> {
                    binding.tvPriorityBadge.setTextColor(ContextCompat.getColor(context, R.color.info))
                    binding.tvPriorityBadge.backgroundTintList = ColorStateList.valueOf(
                        ContextCompat.getColor(context, R.color.info_container)
                    )
                }
            }
            hasTags = true

            if (meta.categoryName != null) {
                binding.tvCategoryBadge.text = meta.categoryName
                binding.tvCategoryBadge.visibility = View.VISIBLE
                hasTags = true
            } else {
                binding.tvCategoryBadge.visibility = View.GONE
            }

            if (meta.dueDateMillis != null) {
                binding.tvDueDateBadge.text = TaskDateClassifier.formatDueBadge(meta.dueDateMillis)
                binding.tvDueDateBadge.visibility = View.VISIBLE
                val bucket = TaskDateClassifier.classify(meta.dueDateMillis)
                val (dueFgRes, dueBgRes) = when {
                    task.isCompleted -> R.color.text_secondary to R.color.surface_variant
                    bucket == DueDateBucket.OVERDUE -> R.color.error to R.color.error_container
                    bucket == DueDateBucket.TODAY -> R.color.primary to R.color.primary_light
                    else -> R.color.warning to R.color.warning_container
                }
                binding.tvDueDateBadge.setTextColor(ContextCompat.getColor(context, dueFgRes))
                binding.tvDueDateBadge.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(context, dueBgRes)
                )
                hasTags = true
            } else if (meta.dueDateLabel != null) {
                binding.tvDueDateBadge.text = meta.dueDateLabel
                binding.tvDueDateBadge.visibility = View.VISIBLE
                val (dueFgRes, dueBgRes) = if (task.isCompleted) {
                    R.color.text_secondary to R.color.surface_variant
                } else {
                    R.color.warning to R.color.warning_container
                }
                binding.tvDueDateBadge.setTextColor(ContextCompat.getColor(context, dueFgRes))
                binding.tvDueDateBadge.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(context, dueBgRes)
                )
                hasTags = true
            } else {
                binding.tvDueDateBadge.visibility = View.GONE
            }

            if (progress != null && progress.totalCount > 0) {
                binding.tvSubtaskBadge.text = "✓ ${progress.formatBadge()}"
                binding.tvSubtaskBadge.visibility = View.VISIBLE
                val fgColor = ContextCompat.getColor(
                    context,
                    if (progress.isAllCompleted) R.color.success else R.color.primary
                )
                val bgColor = ContextCompat.getColor(
                    context,
                    if (progress.isAllCompleted) R.color.success_container else R.color.primary_light
                )
                binding.tvSubtaskBadge.setTextColor(fgColor)
                binding.tvSubtaskBadge.backgroundTintList = ColorStateList.valueOf(bgColor)
                hasTags = true
            } else {
                binding.tvSubtaskBadge.visibility = View.GONE
            }

            binding.layoutTags.visibility = if (hasTags) View.VISIBLE else View.GONE

            binding.root.setOnClickListener {
                val currentPos = bindingAdapterPosition
                val currentTask = if (currentPos != RecyclerView.NO_POSITION) {
                    getTaskAt(currentPos)
                } else {
                    task
                }
                if (currentTask != null) {
                    onEdit(currentTask)
                }
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> SectionHeaderViewHolder(
                ItemTaskSectionHeaderBinding.inflate(inflater, parent, false)
            )
            VIEW_TYPE_EMPTY_HINT -> EmptyActiveHintViewHolder(
                ItemEmptyActiveHintBinding.inflate(inflater, parent, false)
            )
            else -> TaskViewHolder(
                ItemTaskBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is TaskListItem.SectionHeader -> (holder as SectionHeaderViewHolder).bind(item)
            is TaskListItem.EmptyActiveHint -> (holder as EmptyActiveHintViewHolder).bind(item)
            is TaskListItem.TaskRow -> (holder as TaskViewHolder).bind(item)
        }
    }

    private fun formatCompletedTimestamp(completedAtMillis: Long): String {
        val date = Date(completedAtMillis)
        return if (DateUtils.isToday(completedAtMillis)) {
            val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
            "Completed Today, ${timeFmt.format(date)}"
        } else {
            val dateFmt = SimpleDateFormat("MMM dd, h:mm a", Locale.getDefault())
            "Completed ${dateFmt.format(date)}"
        }
    }
}
