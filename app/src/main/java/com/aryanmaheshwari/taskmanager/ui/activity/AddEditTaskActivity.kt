package com.aryanmaheshwari.taskmanager.ui.activity

import android.app.DatePickerDialog
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.widget.addTextChangedListener
import androidx.recyclerview.widget.LinearLayoutManager
import com.aryanmaheshwari.taskmanager.R
import com.aryanmaheshwari.taskmanager.data.local.ChecklistItem
import com.aryanmaheshwari.taskmanager.data.local.Task
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.databinding.ActivityAddEditBinding
import com.aryanmaheshwari.taskmanager.ui.adapter.SubtaskAdapter
import com.aryanmaheshwari.taskmanager.ui.viewmodel.TaskViewModel
import com.aryanmaheshwari.taskmanager.utils.SubtaskIntentHelper
import com.aryanmaheshwari.taskmanager.utils.SubtaskLegacyHelper
import com.aryanmaheshwari.taskmanager.utils.TaskDateClassifier
import com.aryanmaheshwari.taskmanager.utils.setClickFeedback
import com.aryanmaheshwari.taskmanager.utils.setCardFeedback
import com.aryanmaheshwari.taskmanager.utils.setIconButtonFeedback
import com.aryanmaheshwari.taskmanager.utils.TaskPriorityResolver
import com.aryanmaheshwari.taskmanager.utils.TaskDescriptionResolver
import com.aryanmaheshwari.taskmanager.widget.WidgetNavigation
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class AddEditTaskActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAddEditBinding
    private val viewModel: TaskViewModel by viewModels()
    private var taskId = 0
    private var editingTask: Task? = null

    // Selected metadata states
    private var selectedPriority: String? = TaskPriorityResolver.DEFAULT_PRIORITY
    private var selectedCategory: String? = null
    private var selectedDueDate: String? = null
    private var selectedDueDateMillis: Long? = null

    // Interactive Subtasks state
    private lateinit var subtaskAdapter: SubtaskAdapter
    private val draftSubtasks = mutableListOf<ChecklistItem>()
    private var nextDraftId = -1
    private var legacyFallbackChecked = false
    private var pendingLegacyChecklist: List<String> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAddEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Apply visual interaction animations
        binding.btnBack.setIconButtonFeedback()
        binding.btnSave.setClickFeedback()
        binding.btnDelete.setClickFeedback()
        binding.cardPriorityLow.setCardFeedback()
        binding.cardPriorityMedium.setCardFeedback()
        binding.cardPriorityHigh.setCardFeedback()
        binding.cardPriorityUrgent.setCardFeedback()
        binding.cardCategorySelector.setCardFeedback()
        binding.cardDueDateSelector.setCardFeedback()

        // 1. Back Navigation
        binding.btnBack.setOnClickListener { finish() }

        // 1b. Setup Interactive Subtasks RecyclerView & inline add controls
        setupSubtasksSection()

        // 2. Load Task details (by Serializable extra, canonical EXTRA_TASK_ID from widget, or Prefill)
        val task = intent.getSerializableExtra("task") as? Task
        val hasTaskIdExtra = intent.hasExtra(WidgetNavigation.EXTRA_TASK_ID)
        val requestedTaskId = intent.getIntExtra(
            WidgetNavigation.EXTRA_TASK_ID,
            WidgetNavigation.INVALID_TASK_ID
        )

        if (task != null) {
            bindExistingTask(task)
        } else if (hasTaskIdExtra) {
            if (requestedTaskId <= 0) {
                Toast.makeText(this, "Task is no longer available.", Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            binding.btnSave.isEnabled = false
            viewModel.loadTaskById(requestedTaskId) { loadedTask ->
                if (isFinishing || isDestroyed) return@loadTaskById
                if (loadedTask == null) {
                    Toast.makeText(this, "Task is no longer available.", Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    binding.btnSave.isEnabled = true
                    bindExistingTask(loadedTask)
                }
            }
        } else {
            val prefillTitle = intent.getStringExtra("prefill_title")
            val prefillDesc = intent.getStringExtra("prefill_description")
            val prefillTexts = intent.getStringArrayListExtra(SubtaskIntentHelper.EXTRA_PREFILL_CHECKLIST_TEXTS)
            val prefillChecked = intent.getBooleanArrayExtra(SubtaskIntentHelper.EXTRA_PREFILL_CHECKLIST_CHECKED)

            val refinedSubtasks = SubtaskIntentHelper.fromRefineExtras(prefillTexts, prefillChecked)

            if (!prefillTitle.isNullOrBlank()) {
                binding.etTitle.setText(prefillTitle)
                val parsed = parseTaskDescription(prefillDesc ?: "")
                val legacyExtraction = SubtaskLegacyHelper.extractLegacyChecklist(parsed.cleanDescription)
                if (refinedSubtasks.isNotEmpty()) {
                    binding.etDescription.setText(
                        if (legacyExtraction.hasLegacyChecklist) legacyExtraction.cleanDescription
                        else parsed.cleanDescription
                    )
                    draftSubtasks.addAll(refinedSubtasks)
                    nextDraftId = -(draftSubtasks.size + 1)
                } else if (legacyExtraction.hasLegacyChecklist) {
                    binding.etDescription.setText(legacyExtraction.cleanDescription)
                    legacyExtraction.checklistItems.forEachIndexed { idx, text ->
                        draftSubtasks.add(
                            ChecklistItem(
                                id = nextDraftId--,
                                taskId = 0,
                                text = text,
                                isChecked = false,
                                position = idx
                            )
                        )
                    }
                } else {
                    binding.etDescription.setText(parsed.cleanDescription)
                }

                selectedCategory = parsed.category
                selectedDueDate = parsed.dueDate
                selectedDueDateMillis = TaskDateClassifier.parseDueDateAtCreation(parsed.dueDate)
                if (selectedDueDateMillis != null) {
                    selectedDueDate = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())
                        .format(java.util.Date(selectedDueDateMillis!!))
                }
                selectedPriority = parsed.priority?.uppercase()
                
                if (selectedCategory != null) {
                    binding.tvSelectedCategory.text = selectedCategory
                    binding.tvSelectedCategory.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                }
                if (selectedDueDate != null) {
                    binding.tvSelectedDueDate.text = selectedDueDate
                    binding.tvSelectedDueDate.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                }
                selectPriority(selectedPriority)
            } else {
                if (refinedSubtasks.isNotEmpty()) {
                    draftSubtasks.addAll(refinedSubtasks)
                    nextDraftId = -(draftSubtasks.size + 1)
                }
                selectedPriority = TaskPriorityResolver.DEFAULT_PRIORITY
                selectPriority(selectedPriority)
            }
            renderDraftSubtasks()
        }

        // 3. Setup Character Counters and Validation
        binding.etTitle.addTextChangedListener {
            val count = it?.length ?: 0
            binding.tvTitleCount.text = "$count/100"
            if (!it.isNullOrBlank()) binding.tilTitle.error = null
        }

        binding.etDescription.addTextChangedListener {
            val count = it?.length ?: 0
            binding.tvDescriptionCount.text = "$count/500"
        }

        // 4. Setup Priority Toggles
        binding.cardPriorityLow.setOnClickListener { togglePriority("LOW") }
        binding.cardPriorityMedium.setOnClickListener { togglePriority("MEDIUM") }
        binding.cardPriorityHigh.setOnClickListener { togglePriority("HIGH") }
        binding.cardPriorityUrgent.setOnClickListener { togglePriority("URGENT") }

        // 5. Setup List/Category Selector Popup Menu
        val categories = listOf("Work", "Personal", "Learning", "Shopping", "Health")
        binding.cardCategorySelector.setOnClickListener {
            val popup = PopupMenu(this, binding.cardCategorySelector)
            categories.forEach { popup.menu.add(it) }
            popup.menu.add("None")
            popup.setOnMenuItemClickListener { menuItem ->
                val selected = menuItem.title.toString()
                if (selected == "None") {
                    selectedCategory = null
                    binding.tvSelectedCategory.text = "Select a list"
                    binding.tvSelectedCategory.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                } else {
                    selectedCategory = selected
                    binding.tvSelectedCategory.text = selected
                    binding.tvSelectedCategory.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                }
                true
            }
            popup.show()
        }

        // 6. Setup Due Date Picker Dialog
        binding.cardDueDateSelector.setOnClickListener {
            val calendar = Calendar.getInstance().apply {
                selectedDueDateMillis?.let { timeInMillis = it }
            }
            val datePickerDialog = DatePickerDialog(
                this,
                { _, year, month, dayOfMonth ->
                    val selectedCal = Calendar.getInstance().apply {
                        set(year, month, dayOfMonth, 0, 0, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    val sdf = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())
                    val formatted = sdf.format(selectedCal.time)
                    selectedDueDate = formatted
                    selectedDueDateMillis = selectedCal.timeInMillis
                    binding.tvSelectedDueDate.text = formatted
                    binding.tvSelectedDueDate.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                },
                calendar.get(Calendar.YEAR),
                calendar.get(Calendar.MONTH),
                calendar.get(Calendar.DAY_OF_MONTH)
            )
            datePickerDialog.setButton(DatePickerDialog.BUTTON_NEUTRAL, "Clear") { _, _ ->
                selectedDueDate = null
                selectedDueDateMillis = null
                binding.tvSelectedDueDate.text = "Select date"
                binding.tvSelectedDueDate.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
            datePickerDialog.show()
        }

        // 7. Save / Update Click Action
        binding.btnSave.setOnClickListener {
            val title = binding.etTitle.text.toString().trim()
            val userDescription = binding.etDescription.text.toString().trim()

            if (title.isEmpty()) {
                binding.tilTitle.error = "Title cannot be empty"
                return@setOnClickListener
            }
            binding.tilTitle.error = null

            // Capture any typed but unsubmitted subtask text on Save
            val pendingSubtaskText = binding.etNewSubtask.text?.toString()?.trim().orEmpty()
            if (taskId == 0 && pendingSubtaskText.isNotEmpty()) {
                handleAddSubtask(pendingSubtaskText)
                binding.etNewSubtask.text?.clear()
            }

            // Construct DB description containing parsed tags
            val fullDescription = buildTaskDescription(userDescription, selectedPriority, selectedCategory, selectedDueDate)

            val now = System.currentTimeMillis()
            val resolvedPriorityInt = TaskPriority.fromLabel(
                TaskPriorityResolver.resolvePriority(selectedPriority, null)
            )
            val resolvedDueMillis = selectedDueDateMillis
                ?: TaskDateClassifier.parseAbsoluteDueDate(selectedDueDate)
            val resolvedDueLabel = if (resolvedDueMillis == null) {
                selectedDueDate?.takeIf { it.isNotBlank() }
            } else {
                null
            }

            val newTask = editingTask?.copy(
                title = title,
                description = fullDescription,
                priority = resolvedPriorityInt,
                dueDateMillis = resolvedDueMillis,
                dueDateLabel = resolvedDueLabel,
                updatedAt = now
            ) ?: Task(
                id = taskId,
                title = title,
                description = fullDescription,
                priority = resolvedPriorityInt,
                dueDateMillis = resolvedDueMillis,
                dueDateLabel = resolvedDueLabel,
                createdAt = now,
                updatedAt = now
            )
            if (taskId == 0) {
                if (draftSubtasks.isEmpty()) {
                    viewModel.insert(newTask)
                    finish()
                } else {
                    binding.btnSave.isEnabled = false
                    viewModel.insertWithSubtasks(newTask, draftSubtasks.toList()) { success ->
                        if (success) {
                            finish()
                        } else {
                            binding.btnSave.isEnabled = true
                            Toast.makeText(this, "Failed to save task and subtasks", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } else {
                binding.btnSave.isEnabled = false
                binding.etNewSubtask.text?.clear()
                viewModel.updateWithOptionalSubtask(newTask, pendingSubtaskText) {
                    finish()
                }
            }
        }
    }

    // ---------- Existing Task Binding Helper ----------

    private fun bindExistingTask(task: Task) {
        editingTask = task
        taskId = task.id
        binding.etTitle.setText(task.title)

        // Parse existing task metadata from description
        val parsed = parseTaskDescription(task.description)
        val legacyExtraction = SubtaskLegacyHelper.extractLegacyChecklist(parsed.cleanDescription)
        if (legacyExtraction.hasLegacyChecklist) {
            pendingLegacyChecklist = legacyExtraction.checklistItems
            binding.etDescription.setText(legacyExtraction.cleanDescription)
        } else {
            binding.etDescription.setText(parsed.cleanDescription)
        }

        selectedCategory = parsed.category
        if (selectedCategory != null) {
            binding.tvSelectedCategory.text = selectedCategory
            binding.tvSelectedCategory.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }

        selectedDueDateMillis = task.dueDateMillis
            ?: TaskDateClassifier.parseAbsoluteDueDate(task.dueDateLabel)
            ?: TaskDateClassifier.parseAbsoluteDueDate(parsed.dueDate)
        selectedDueDate = when {
            selectedDueDateMillis != null -> SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())
                .format(java.util.Date(selectedDueDateMillis!!))
            !task.dueDateLabel.isNullOrBlank() -> task.dueDateLabel
            else -> parsed.dueDate
        }
        if (selectedDueDate != null) {
            binding.tvSelectedDueDate.text = selectedDueDate
            binding.tvSelectedDueDate.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }

        selectedPriority = if (task.priority != TaskPriority.LOW) {
            TaskPriority.toLabel(task.priority)
        } else {
            parsed.priority?.uppercase()
        }
        selectPriority(selectedPriority)

        // Observe Room-backed subtasks for existing task (prefer Room rows; conservative fallback once)
        observeExistingSubtasks(taskId)

        // Setup Delete Task trigger shown on Screen C
        binding.btnDelete.visibility = View.VISIBLE
        binding.btnDelete.setOnClickListener {
            viewModel.delete(task)
            Toast.makeText(this, "Task deleted", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    // ---------- Interactive Subtasks Helpers ----------

    private fun setupSubtasksSection() {
        subtaskAdapter = SubtaskAdapter(
            onToggle = { item, isChecked ->
                if (taskId > 0) {
                    viewModel.toggleSubtask(item.id, isChecked)
                } else {
                    val idx = draftSubtasks.indexOfFirst { it.id == item.id }
                    if (idx != -1) {
                        draftSubtasks[idx] = draftSubtasks[idx].copy(isChecked = isChecked)
                        renderDraftSubtasks()
                    }
                }
            },
            onDelete = { item ->
                if (taskId > 0) {
                    viewModel.deleteSubtask(item)
                } else {
                    draftSubtasks.removeAll { it.id == item.id }
                    // Re-normalize sequential positions in draft list
                    draftSubtasks.forEachIndexed { index, current ->
                        if (current.position != index) {
                            draftSubtasks[index] = current.copy(position = index)
                        }
                    }
                    renderDraftSubtasks()
                }
            }
        )

        binding.rvSubtasks.layoutManager = LinearLayoutManager(this)
        binding.rvSubtasks.adapter = subtaskAdapter

        binding.btnAddSubtask.setIconButtonFeedback()
        binding.btnAddSubtask.setOnClickListener {
            val text = binding.etNewSubtask.text?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                handleAddSubtask(text)
                binding.etNewSubtask.text?.clear()
            }
        }

        binding.etNewSubtask.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                val text = binding.etNewSubtask.text?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    handleAddSubtask(text)
                    binding.etNewSubtask.text?.clear()
                }
                true
            } else {
                false
            }
        }
    }

    private fun handleAddSubtask(text: String) {
        if (taskId > 0) {
            viewModel.addSubtask(taskId, text)
        } else {
            draftSubtasks.add(
                ChecklistItem(
                    id = nextDraftId--,
                    taskId = 0,
                    text = text,
                    isChecked = false,
                    position = draftSubtasks.size
                )
            )
            renderDraftSubtasks()
        }
    }

    private fun observeExistingSubtasks(existingTaskId: Int) {
        viewModel.getChecklistItems(existingTaskId).observe(this) { items ->
            if (!legacyFallbackChecked) {
                legacyFallbackChecked = true
                if (items.isEmpty() && pendingLegacyChecklist.isNotEmpty()) {
                    viewModel.importLegacySubtasksIfEmpty(existingTaskId, pendingLegacyChecklist)
                    pendingLegacyChecklist = emptyList()
                    return@observe
                }
                pendingLegacyChecklist = emptyList()
            }
            subtaskAdapter.submitList(items.map { it.copy() })
            updateSubtaskProgressUI(items)
        }
    }

    private fun renderDraftSubtasks() {
        subtaskAdapter.submitList(draftSubtasks.map { it.copy() })
        updateSubtaskProgressUI(draftSubtasks)
    }

    private fun updateSubtaskProgressUI(items: List<ChecklistItem>) {
        val total = items.size
        if (total == 0) {
            binding.rvSubtasks.visibility = View.GONE
            binding.tvSubtaskProgress.visibility = View.GONE
            binding.progressSubtasks.visibility = View.GONE
            return
        }

        val completed = items.count { it.isChecked }
        val allDone = completed >= total

        binding.rvSubtasks.visibility = View.VISIBLE
        binding.tvSubtaskProgress.visibility = View.VISIBLE
        binding.progressSubtasks.visibility = View.VISIBLE

        binding.tvSubtaskProgress.text = "$completed/$total done"
        binding.progressSubtasks.max = total
        binding.progressSubtasks.progress = completed

        val fgColor = ContextCompat.getColor(this, if (allDone) R.color.success else R.color.primary)
        val bgColor = ContextCompat.getColor(this, if (allDone) R.color.success_container else R.color.primary_light)
        binding.tvSubtaskProgress.setTextColor(fgColor)
        binding.tvSubtaskProgress.backgroundTintList = ColorStateList.valueOf(bgColor)
        binding.progressSubtasks.progressTintList = ColorStateList.valueOf(fgColor)
    }

    // ---------- Helper Methods ----------

    private fun togglePriority(priority: String) {
        selectedPriority = if (selectedPriority == priority) null else priority
        selectPriority(selectedPriority)
    }

    private fun selectPriority(priority: String?) {
        val defaultBg = ContextCompat.getColor(this, R.color.bg_main)
        val dividerColor = ContextCompat.getColor(this, R.color.divider)
        val defaultStroke = (1 * resources.displayMetrics.density).toInt()

        // Reset backgrounds and strokes
        binding.cardPriorityLow.setCardBackgroundColor(defaultBg)
        binding.cardPriorityLow.strokeColor = dividerColor
        binding.cardPriorityLow.strokeWidth = defaultStroke

        binding.cardPriorityMedium.setCardBackgroundColor(defaultBg)
        binding.cardPriorityMedium.strokeColor = dividerColor
        binding.cardPriorityMedium.strokeWidth = defaultStroke

        binding.cardPriorityHigh.setCardBackgroundColor(defaultBg)
        binding.cardPriorityHigh.strokeColor = dividerColor
        binding.cardPriorityHigh.strokeWidth = defaultStroke

        binding.cardPriorityUrgent.setCardBackgroundColor(defaultBg)
        binding.cardPriorityUrgent.strokeColor = dividerColor
        binding.cardPriorityUrgent.strokeWidth = defaultStroke

        val activeStroke = (1.5f * resources.displayMetrics.density).toInt()

        when (priority) {
            "LOW" -> {
                binding.cardPriorityLow.setCardBackgroundColor(ContextCompat.getColor(this, R.color.success_container))
                binding.cardPriorityLow.strokeColor = ContextCompat.getColor(this, R.color.success)
                binding.cardPriorityLow.strokeWidth = activeStroke
            }
            "MEDIUM" -> {
                binding.cardPriorityMedium.setCardBackgroundColor(ContextCompat.getColor(this, R.color.warning_container))
                binding.cardPriorityMedium.strokeColor = ContextCompat.getColor(this, R.color.warning)
                binding.cardPriorityMedium.strokeWidth = activeStroke
            }
            "HIGH" -> {
                binding.cardPriorityHigh.setCardBackgroundColor(ContextCompat.getColor(this, R.color.error_container))
                binding.cardPriorityHigh.strokeColor = ContextCompat.getColor(this, R.color.error)
                binding.cardPriorityHigh.strokeWidth = activeStroke
            }
            "URGENT" -> {
                binding.cardPriorityUrgent.setCardBackgroundColor(ContextCompat.getColor(this, R.color.primary_light))
                binding.cardPriorityUrgent.strokeColor = ContextCompat.getColor(this, R.color.primary)
                binding.cardPriorityUrgent.strokeWidth = activeStroke
            }
        }
    }

    data class ParsedFields(
        val cleanDescription: String,
        val priority: String?,
        val category: String?,
        val dueDate: String?
    )

    private fun parseTaskDescription(description: String): ParsedFields {
        var priority: String? = null
        var category: String? = null
        var dueDate: String? = null
        val cleanLines = mutableListOf<String>()

        val lines = description.split("\n")
        for (line in lines) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith("Priority:") -> {
                    val rawP = trimmed.substringAfter("Priority:").trim()
                    if (rawP.isNotBlank() && !rawP.equals("null", ignoreCase = true)) {
                        priority = rawP.uppercase()
                    }
                }
                trimmed.startsWith("Category:") -> {
                    val rawC = trimmed.substringAfter("Category:").trim()
                    if (rawC.isNotBlank() && !rawC.equals("null", ignoreCase = true)) {
                        category = rawC
                    }
                }
                trimmed.startsWith("Due:") -> {
                    val rawD = trimmed.substringAfter("Due:").trim()
                    if (rawD.isNotBlank() && !rawD.equals("null", ignoreCase = true)) {
                        dueDate = rawD
                    }
                }
                trimmed.equals("null", ignoreCase = true) -> {
                    // Ignore legacy literal "null" line
                }
                else -> {
                    cleanLines.add(line)
                }
            }
        }
        val cleanDesc = TaskDescriptionResolver.cleanText(cleanLines.joinToString("\n"))
        val resolvedPriority = TaskPriorityResolver.resolvePriority(priority, null)
        return ParsedFields(cleanDesc, resolvedPriority, category, dueDate)
    }

    private fun buildTaskDescription(
        userDescription: String,
        priority: String?,
        category: String?,
        dueDate: String?
    ): String {
        val cleanDesc = TaskDescriptionResolver.cleanText(userDescription)
        val resolvedPriority = TaskPriorityResolver.resolvePriority(priority, null)
        val cleanCat = TaskDescriptionResolver.cleanText(category)
        val cleanDue = TaskDescriptionResolver.cleanText(dueDate)

        val builder = java.lang.StringBuilder()
        if (cleanDesc.isNotBlank()) {
            builder.append(cleanDesc)
            builder.append("\n\n")
        }
        builder.append("Priority: $resolvedPriority\n")
        if (cleanCat.isNotBlank()) {
            builder.append("Category: $cleanCat\n")
        }
        if (cleanDue.isNotBlank()) {
            builder.append("Due: $cleanDue\n")
        }
        return builder.toString().trim()
    }
}