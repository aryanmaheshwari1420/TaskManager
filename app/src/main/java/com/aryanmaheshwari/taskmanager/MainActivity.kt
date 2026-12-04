package com.aryanmaheshwari.taskmanager

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.view.LayoutInflater
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.recyclerview.widget.LinearLayoutManager
import com.aryanmaheshwari.taskmanager.data.local.TaskPriority
import com.aryanmaheshwari.taskmanager.databinding.ActivityMainBinding
import com.aryanmaheshwari.taskmanager.ui.activity.AddEditTaskActivity
import com.aryanmaheshwari.taskmanager.ui.activity.AiTaskGeneratorBottomSheet
import com.aryanmaheshwari.taskmanager.ui.adapter.TaskAdapter
import com.aryanmaheshwari.taskmanager.ui.viewmodel.TaskUiEvent
import com.aryanmaheshwari.taskmanager.ui.viewmodel.TaskViewModel
import com.aryanmaheshwari.taskmanager.utils.AdManager
import com.aryanmaheshwari.taskmanager.utils.TaskFilterEngine
import com.aryanmaheshwari.taskmanager.utils.TaskFilterState
import com.aryanmaheshwari.taskmanager.utils.TaskViewCounts
import com.aryanmaheshwari.taskmanager.utils.TaskViewFilter
import com.aryanmaheshwari.taskmanager.widget.TaskWidgetProvider
import com.aryanmaheshwari.taskmanager.widget.WidgetLaunchDestination
import com.aryanmaheshwari.taskmanager.widget.WidgetNavigation
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.MobileAds
import com.google.android.material.chip.Chip
import com.google.android.material.snackbar.Snackbar
import androidx.recyclerview.widget.ItemTouchHelper
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import com.google.android.gms.ads.RequestConfiguration
import com.aryanmaheshwari.taskmanager.utils.setClickFeedback
import com.aryanmaheshwari.taskmanager.utils.setCardFeedback
import com.aryanmaheshwari.taskmanager.utils.NetworkMonitor

/**
 * MainActivity handles the task list and ad integration points.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: TaskViewModel by viewModels()
    private lateinit var adapter: TaskAdapter
    private lateinit var networkMonitor: NetworkMonitor
    private var pendingWidgetQuickAdd = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Check Onboarding status
        val sharedPref = getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        if (!sharedPref.getBoolean("finished", false)) {
            startActivity(Intent(this, com.aryanmaheshwari.taskmanager.ui.activity.OnboardingActivity::class.java))
            finish()
            return
        }

        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Initialize Network Monitor
        networkMonitor = NetworkMonitor(this)
        networkMonitor.isOnline.observe(this) { isOnline ->
            if (isOnline) {
                binding.tvConnectivityStatus.visibility = View.GONE
            } else {
                binding.tvConnectivityStatus.visibility = View.VISIBLE
            }
        }

        // 1. Initialize AdMob and Load Ads
        val requestConfiguration = RequestConfiguration.Builder()
            .setTagForChildDirectedTreatment(
                RequestConfiguration.TAG_FOR_CHILD_DIRECTED_TREATMENT_UNSPECIFIED
            )
            .setTagForUnderAgeOfConsent(
                RequestConfiguration.TAG_FOR_UNDER_AGE_OF_CONSENT_FALSE
            )
            .setMaxAdContentRating(
                RequestConfiguration.MAX_AD_CONTENT_RATING_T
            )
            .build()

        MobileAds.setRequestConfiguration(requestConfiguration)

        MobileAds.initialize(this){
            loadAds()
        }

        // 2. Setup Task Adapter (Active & Completed sections with interactive checkboxes)
        adapter = TaskAdapter(
            onEdit = { task ->
                val intent = Intent(this, AddEditTaskActivity::class.java)
                intent.putExtra("task", task)
                intent.putExtra(WidgetNavigation.EXTRA_TASK_ID, task.id)
                startActivity(intent)
            },
            onToggleComplete = { task ->
                viewModel.toggleTaskCompletion(task)
            },
            onToggleCompletedSection = {
                viewModel.toggleCompletedSection()
            }
        )

        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter

        // Pre-allocate swipe backgrounds & tinted icons (light/dark theme-aware, zero per-frame allocs)
        val density = resources.displayMetrics.density
        val marginHorizontal = (16 * density).toInt()
        val marginBottom = (12 * density).toInt()
        val cornerRadiusPx = 16 * density

        val deleteBg = GradientDrawable().apply {
            setColor(ContextCompat.getColor(this@MainActivity, R.color.error))
            cornerRadius = cornerRadiusPx
        }
        val completeBg = GradientDrawable().apply {
            setColor(ContextCompat.getColor(this@MainActivity, R.color.success))
            cornerRadius = cornerRadiusPx
        }
        val restoreBg = GradientDrawable().apply {
            setColor(ContextCompat.getColor(this@MainActivity, R.color.primary))
            cornerRadius = cornerRadiusPx
        }

        val whiteColor = ContextCompat.getColor(this, R.color.white)
        val deleteIcon = ContextCompat.getDrawable(this, R.drawable.ic_delete)?.mutate()?.also {
            DrawableCompat.setTint(it, whiteColor)
        }
        val completeIcon = ContextCompat.getDrawable(this, R.drawable.ic_check_circle)?.mutate()?.also {
            DrawableCompat.setTint(it, whiteColor)
        }
        val restoreIcon = ContextCompat.getDrawable(this, R.drawable.ic_restore)?.mutate()?.also {
            DrawableCompat.setTint(it, whiteColor)
        }

        val swipeHandler = object : ItemTouchHelper.SimpleCallback(
            0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun getSwipeDirs(
                recyclerView: androidx.recyclerview.widget.RecyclerView,
                viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder
            ): Int {
                // Only task cards are swipeable; section headers & hints are not
                if (viewHolder !is TaskAdapter.TaskViewHolder) return 0
                return super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getSwipeThreshold(viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder): Float =
                0.4f

            override fun onMove(
                recyclerView: androidx.recyclerview.widget.RecyclerView,
                viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder,
                target: androidx.recyclerview.widget.RecyclerView.ViewHolder
            ): Boolean = false

            override fun onSwiped(viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder, direction: Int) {
                val position = viewHolder.bindingAdapterPosition
                val task = adapter.getTaskAt(position) ?: return
                when (direction) {
                    ItemTouchHelper.RIGHT -> viewModel.toggleTaskCompletion(task)
                    ItemTouchHelper.LEFT -> viewModel.deleteTaskWithUndo(task)
                }
            }

            override fun onChildDraw(
                c: Canvas,
                recyclerView: androidx.recyclerview.widget.RecyclerView,
                viewHolder: androidx.recyclerview.widget.RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                if (viewHolder !is TaskAdapter.TaskViewHolder) {
                    super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
                    return
                }

                val itemView = viewHolder.itemView
                val verticalSpace = (itemView.height - marginBottom).coerceAtLeast(0)
                val task = adapter.getTaskAt(viewHolder.bindingAdapterPosition)

                if (dX > 0) {
                    val isCompletedTask = task?.isCompleted == true
                    val background = if (isCompletedTask) restoreBg else completeBg
                    val icon = if (isCompletedTask) restoreIcon else completeIcon
                    val iconHeight = icon?.intrinsicHeight ?: 0
                    val iconWidth = icon?.intrinsicWidth ?: 0
                    val iconMargin = ((verticalSpace - iconHeight) / 2).coerceAtLeast(0)

                    val rightBounds = (itemView.left + marginHorizontal + dX.toInt())
                        .coerceAtMost(itemView.right - marginHorizontal)
                    background.setBounds(
                        itemView.left + marginHorizontal,
                        itemView.top,
                        rightBounds,
                        itemView.bottom - marginBottom
                    )
                    background.draw(c)

                    if (dX > iconWidth + iconMargin) {
                        icon?.setBounds(
                            itemView.left + marginHorizontal + iconMargin,
                            itemView.top + iconMargin,
                            itemView.left + marginHorizontal + iconMargin + iconWidth,
                            itemView.top + iconMargin + iconHeight
                        )
                        icon?.draw(c)
                    }
                } else if (dX < 0) {
                    val icon = deleteIcon
                    val iconHeight = icon?.intrinsicHeight ?: 0
                    val iconWidth = icon?.intrinsicWidth ?: 0
                    val iconMargin = ((verticalSpace - iconHeight) / 2).coerceAtLeast(0)

                    val leftBounds = (itemView.right - marginHorizontal + dX.toInt())
                        .coerceAtLeast(itemView.left + marginHorizontal)
                    deleteBg.setBounds(
                        leftBounds,
                        itemView.top,
                        itemView.right - marginHorizontal,
                        itemView.bottom - marginBottom
                    )
                    deleteBg.draw(c)

                    if (-dX > iconWidth + iconMargin) {
                        icon?.setBounds(
                            itemView.right - marginHorizontal - iconMargin - iconWidth,
                            itemView.top + iconMargin,
                            itemView.right - marginHorizontal - iconMargin,
                            itemView.top + iconMargin + iconHeight
                        )
                        icon?.draw(c)
                    }
                }

                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }
        }

        ItemTouchHelper(swipeHandler).attachToRecyclerView(binding.recyclerView)

        // Section headers are rendered inside TaskAdapter
        binding.layoutTaskHeader.visibility = View.GONE

        // 2b. Setup View Switcher & Combined Filters
        setupViewAndFilterControls()

        // 3. Observers
        viewModel.taskListItems.observe(this) { items ->
            adapter.submitList(items)
            val isEmpty = items.isEmpty()
            binding.layoutEmptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
            binding.recyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE
            if (isEmpty) {
                renderEmptyState(viewModel.filterState.value ?: TaskFilterState())
            }
        }

        viewModel.filterState.observe(this) { state ->
            renderFilterState(state, viewModel.viewCounts.value ?: TaskViewCounts())
        }

        viewModel.viewCounts.observe(this) { counts ->
            renderViewChips(viewModel.filterState.value ?: TaskFilterState(), counts)
        }

        viewModel.availableCategories.observe(this) {
            // LiveData kept active so the category filter menu always reflects current custom categories
        }

        viewModel.allTasks.observe(this) {
            updatePremiumUI()
            if (pendingWidgetQuickAdd) {
                pendingWidgetQuickAdd = false
                openAddTaskFlow()
            }
        }

        viewModel.uiEvent.observe(this) { event ->
            if (event == null) return@observe
            viewModel.consumeUiEvent()
            when (event) {
                is TaskUiEvent.TaskDeleted -> {
                    val snackbar = Snackbar.make(binding.root, "Task deleted", Snackbar.LENGTH_LONG)
                        .setAnchorView(binding.layoutActionZone)
                        .setAction("UNDO") {
                            viewModel.undoDelete(event.token)
                        }
                    snackbar.addCallback(object : Snackbar.Callback() {
                        override fun onDismissed(transientBottomBar: Snackbar?, dismissEvent: Int) {
                            if (dismissEvent != DISMISS_EVENT_ACTION) {
                                viewModel.discardUndo(event.token)
                            }
                        }
                    })
                    snackbar.show()
                }
                is TaskUiEvent.OperationError -> {
                    Snackbar.make(binding.root, event.message, Snackbar.LENGTH_SHORT)
                        .setAnchorView(binding.layoutActionZone)
                        .show()
                }
            }
        }

        // 4. Command Dock - Add Task
        binding.btnDockAddTask.setOnClickListener {
            openAddTaskFlow()
        }

        // 5. Reward Ad Integration
        val triggerPremiumAd = View.OnClickListener {
            if (viewModel.isPremium) return@OnClickListener
            showPremiumExplanationDialog {
                Toast.makeText(this, "Loading ad...", Toast.LENGTH_SHORT).show()
                AdManager.showRewardedAd(
                    activity = this,
                    onUserEarnedReward = {
                        viewModel.setPremiumForToday()
                        updatePremiumUI()
                        Toast.makeText(this, "Premium workspace unlocked!", Toast.LENGTH_LONG).show()
                    },
                    onAdDismissed = {
                        // AdManager automatically preloads the next rewarded ad using applicationContext
                    }
                )
            }
        }
        binding.premiumCard.setOnClickListener(triggerPremiumAd)
        binding.btnUnlockPremium.setOnClickListener(triggerPremiumAd)

        // 6. AI Architect Actions
        val openAiSheet = View.OnClickListener {
            AiTaskGeneratorBottomSheet().show(
                supportFragmentManager,
                AiTaskGeneratorBottomSheet.TAG
            )
        }
        binding.btnDockAiGenerator.setOnClickListener(openAiSheet)
        binding.btnAiHeroAction.setOnClickListener(openAiSheet)

        // Apply visual interaction animations
        binding.btnDockAddTask.setClickFeedback()
        binding.premiumCard.setCardFeedback()
        binding.btnUnlockPremium.setClickFeedback()
        binding.btnDockAiGenerator.setClickFeedback()
        binding.btnAiHeroAction.setClickFeedback()
        binding.aiHeroCard.setCardFeedback()

        // 6. Search Functionality & Focus animation
        binding.searchView.setOnQueryTextFocusChangeListener { _, hasFocus ->
            val strokeColor = if (hasFocus) {
                ContextCompat.getColor(this, R.color.primary)
            } else {
                ContextCompat.getColor(this, R.color.divider)
            }
            binding.searchCard.strokeColor = strokeColor
        }

        binding.searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?) = false
            override fun onQueryTextChange(newText: String?): Boolean {
                viewModel.setSearchQuery(newText ?: "")
                return true
            }
        })

        // Handle widget launch actions on cold start (not on rotation/recreation)
        if (savedInstanceState == null) {
            handleWidgetIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWidgetIntent(intent)
    }

    private fun handleWidgetIntent(incomingIntent: Intent?) {
        val destination = WidgetNavigation.resolveDestination(incomingIntent)
        WidgetNavigation.clearWidgetExtras(incomingIntent)

        when (destination) {
            WidgetLaunchDestination.None -> Unit
            is WidgetLaunchDestination.OpenTask -> {
                val editIntent = Intent(this, AddEditTaskActivity::class.java).apply {
                    putExtra(WidgetNavigation.EXTRA_TASK_ID, destination.taskId)
                }
                startActivity(editIntent)
            }
            WidgetLaunchDestination.QuickAdd -> {
                if (viewModel.isPremium || viewModel.allTasks.value != null) {
                    openAddTaskFlow()
                } else {
                    // Cold start: wait for initial Room allTasks emission to enforce free-tier limit accurately
                    pendingWidgetQuickAdd = true
                }
            }
            WidgetLaunchDestination.InvalidTask -> {
                Toast.makeText(this, "Task is no longer available.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openAddTaskFlow() {
        if (viewModel.canAddTask()) {
            startActivity(Intent(this, AddEditTaskActivity::class.java))
        } else {
            showPremiumExplanationDialog {
                Toast.makeText(this, "Loading ad...", Toast.LENGTH_SHORT).show()
                AdManager.showRewardedAd(
                    activity = this,
                    onUserEarnedReward = {
                        viewModel.setPremiumForToday()
                        updatePremiumUI()
                        Toast.makeText(this, "Premium workspace unlocked!", Toast.LENGTH_LONG).show()
                        startActivity(Intent(this, AddEditTaskActivity::class.java))
                    },
                    onAdDismissed = {
                        // AdManager automatically preloads the next rewarded ad using applicationContext
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            binding.adView.resume()
        }
        viewModel.refreshDateClassification()
        TaskWidgetProvider.refreshIfDateOrTimezoneChanged(this)
        if (viewModel.checkAndResetInterstitialTrigger()) {
            AdManager.showInterstitialAd(this) {
                // AdManager automatically preloads the next interstitial ad using applicationContext
            }
        }
        if (::binding.isInitialized) {
            updatePremiumUI()
        }
    }

    override fun onPause() {
        if (::binding.isInitialized) {
            binding.adView.pause()
        }
        super.onPause()
    }

    private fun setupViewAndFilterControls() {
        binding.chipViewAll.setOnClickListener { viewModel.setViewFilter(TaskViewFilter.ALL) }
        binding.chipViewToday.setOnClickListener { viewModel.setViewFilter(TaskViewFilter.TODAY) }
        binding.chipViewUpcoming.setOnClickListener { viewModel.setViewFilter(TaskViewFilter.UPCOMING) }
        binding.chipViewOverdue.setOnClickListener { viewModel.setViewFilter(TaskViewFilter.OVERDUE) }

        binding.chipFilterPriority.setOnClickListener { showPriorityFilterMenu(it) }
        binding.chipFilterPriority.setOnCloseIconClickListener { viewModel.clearPriorityFilter() }

        binding.chipFilterCategory.setOnClickListener { showCategoryFilterMenu(it) }
        binding.chipFilterCategory.setOnCloseIconClickListener { viewModel.clearCategoryFilter() }

        val resetFiltersAction = View.OnClickListener {
            viewModel.resetAllFilters()
            binding.searchView.setQuery("", false)
            binding.searchView.clearFocus()
        }
        binding.chipResetFilters.setOnClickListener(resetFiltersAction)
        binding.btnEmptyResetFilters.setOnClickListener(resetFiltersAction)
    }

    private fun showPriorityFilterMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 0, 0, "All Priorities")
        menu.menu.add(0, 1, 1, "Urgent")
        menu.menu.add(0, 2, 2, "High")
        menu.menu.add(0, 3, 3, "Medium")
        menu.menu.add(0, 4, 4, "Low")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                0 -> viewModel.clearPriorityFilter()
                1 -> viewModel.setPriorityFilter(TaskPriority.URGENT)
                2 -> viewModel.setPriorityFilter(TaskPriority.HIGH)
                3 -> viewModel.setPriorityFilter(TaskPriority.MEDIUM)
                4 -> viewModel.setPriorityFilter(TaskPriority.LOW)
            }
            true
        }
        menu.show()
    }

    private fun showCategoryFilterMenu(anchor: View) {
        val categories = viewModel.availableCategories.value
            ?.takeIf { it.isNotEmpty() }
            ?: TaskFilterEngine.DEFAULT_CATEGORIES
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 0, 0, "All Categories")
        categories.forEachIndexed { index, category ->
            menu.menu.add(0, index + 1, index + 1, category)
        }
        menu.setOnMenuItemClickListener { item ->
            if (item.itemId == 0) {
                viewModel.clearCategoryFilter()
            } else {
                val selected = categories.getOrNull(item.itemId - 1)
                viewModel.setCategoryFilter(selected)
            }
            true
        }
        menu.show()
    }

    private fun renderFilterState(state: TaskFilterState, counts: TaskViewCounts) {
        renderViewChips(state, counts)

        // Keep SearchView text synced (e.g., across configuration changes)
        val currentQuery = binding.searchView.query?.toString() ?: ""
        if (currentQuery != state.searchQuery) {
            binding.searchView.setQuery(state.searchQuery, false)
        }

        // Priority chip appearance
        if (state.priority != null) {
            binding.chipFilterPriority.text = "Priority: ${formatPriorityLabel(state.priority)}"
            binding.chipFilterPriority.isCloseIconVisible = true
            styleSecondaryFilterChip(binding.chipFilterPriority, isActive = true)
        } else {
            binding.chipFilterPriority.text = "Priority ▾"
            binding.chipFilterPriority.isCloseIconVisible = false
            styleSecondaryFilterChip(binding.chipFilterPriority, isActive = false)
        }

        // Category chip appearance
        if (!state.category.isNullOrBlank()) {
            binding.chipFilterCategory.text = "Category: ${state.category}"
            binding.chipFilterCategory.isCloseIconVisible = true
            styleSecondaryFilterChip(binding.chipFilterCategory, isActive = true)
        } else {
            binding.chipFilterCategory.text = "Category ▾"
            binding.chipFilterCategory.isCloseIconVisible = false
            styleSecondaryFilterChip(binding.chipFilterCategory, isActive = false)
        }

        // Reset button visibility
        binding.chipResetFilters.visibility = if (state.hasAnyFilter) View.VISIBLE else View.GONE

        // Keep AI hero card on the unfiltered All workspace; hide on focused date/filter views for clarity
        binding.aiHeroCard.visibility =
            if (state.view == TaskViewFilter.ALL && !state.hasAnyFilter) View.VISIBLE else View.GONE

        if (binding.layoutEmptyState.visibility == View.VISIBLE) {
            renderEmptyState(state)
        }
    }

    private fun renderViewChips(state: TaskFilterState, counts: TaskViewCounts) {
        binding.chipViewAll.text = if (counts.allActive > 0) "All (${counts.allActive})" else "All"
        binding.chipViewToday.text = if (counts.today > 0) "Today (${counts.today})" else "Today"
        binding.chipViewUpcoming.text = if (counts.upcoming > 0) "Upcoming (${counts.upcoming})" else "Upcoming"
        binding.chipViewOverdue.text = if (counts.overdue > 0) "Overdue (${counts.overdue})" else "Overdue"

        binding.chipViewAll.isChecked = state.view == TaskViewFilter.ALL
        binding.chipViewToday.isChecked = state.view == TaskViewFilter.TODAY
        binding.chipViewUpcoming.isChecked = state.view == TaskViewFilter.UPCOMING
        binding.chipViewOverdue.isChecked = state.view == TaskViewFilter.OVERDUE

        styleViewChip(binding.chipViewAll, isSelected = state.view == TaskViewFilter.ALL, isUrgentAlert = false)
        styleViewChip(binding.chipViewToday, isSelected = state.view == TaskViewFilter.TODAY, isUrgentAlert = false)
        styleViewChip(binding.chipViewUpcoming, isSelected = state.view == TaskViewFilter.UPCOMING, isUrgentAlert = false)
        styleViewChip(
            binding.chipViewOverdue,
            isSelected = state.view == TaskViewFilter.OVERDUE,
            isUrgentAlert = counts.overdue > 0
        )
    }

    private fun styleViewChip(chip: Chip, isSelected: Boolean, isUrgentAlert: Boolean) {
        val (bgRes, strokeRes, textRes) = when {
            isSelected && isUrgentAlert -> Triple(R.color.error_container, R.color.error, R.color.error)
            isSelected -> Triple(R.color.primary_light, R.color.primary, R.color.primary)
            isUrgentAlert -> Triple(R.color.bg_card, R.color.error, R.color.error)
            else -> Triple(R.color.bg_card, R.color.divider, R.color.text_secondary)
        }
        chip.chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this, bgRes))
        chip.chipStrokeColor = ColorStateList.valueOf(ContextCompat.getColor(this, strokeRes))
        chip.setTextColor(ContextCompat.getColor(this, textRes))
    }

    private fun styleSecondaryFilterChip(chip: Chip, isActive: Boolean) {
        val (bgRes, strokeRes, textRes) = if (isActive) {
            Triple(R.color.primary_light, R.color.primary, R.color.primary)
        } else {
            Triple(R.color.bg_card, R.color.divider, R.color.text_secondary)
        }
        chip.chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this, bgRes))
        chip.chipStrokeColor = ColorStateList.valueOf(ContextCompat.getColor(this, strokeRes))
        chip.setTextColor(ContextCompat.getColor(this, textRes))
    }

    private fun renderEmptyState(state: TaskFilterState) {
        if (state.hasAnyFilter) {
            binding.tvEmptyTitle.text = "No matching tasks"
            val scopeLabel = when (state.view) {
                TaskViewFilter.ALL -> "your workspace"
                TaskViewFilter.TODAY -> "Today"
                TaskViewFilter.UPCOMING -> "Upcoming"
                TaskViewFilter.OVERDUE -> "Overdue"
            }
            binding.tvEmptySubtitle.text = "No tasks in $scopeLabel match your current search or filters."
            binding.btnEmptyResetFilters.visibility = View.VISIBLE
            return
        }

        binding.btnEmptyResetFilters.visibility = View.GONE
        when (state.view) {
            TaskViewFilter.TODAY -> {
                binding.tvEmptyTitle.text = "Nothing due today"
                binding.tvEmptySubtitle.text = "You're clear for today. Add a task with today's date to focus on it here."
            }
            TaskViewFilter.UPCOMING -> {
                binding.tvEmptyTitle.text = "No upcoming tasks"
                binding.tvEmptySubtitle.text = "Schedule tasks with future due dates to plan your days ahead."
            }
            TaskViewFilter.OVERDUE -> {
                binding.tvEmptyTitle.text = "No overdue tasks"
                binding.tvEmptySubtitle.text = "You're all caught up! None of your active tasks are past due."
            }
            TaskViewFilter.ALL -> {
                binding.tvEmptyTitle.text = "Your workspace is ready."
                binding.tvEmptySubtitle.text = "Add a manual goal, or ask the AI architect to outline one for you."
            }
        }
    }

    private fun formatPriorityLabel(priority: Int): String = when (priority) {
        TaskPriority.URGENT -> "Urgent"
        TaskPriority.HIGH -> "High"
        TaskPriority.MEDIUM -> "Medium"
        else -> "Low"
    }

    private fun loadAds() {
        // ID and Size are set in XML via @string/banner_ad_unit_id and app:adSize
        val adRequest = AdRequest.Builder().build()
        binding.adView.loadAd(adRequest)

        AdManager.loadInterstitialAd(this)
        AdManager.loadRewardedAd(this)
    }

    private fun showPremiumExplanationDialog(onConfirm: () -> Unit) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_premium_explanation, null)
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this, R.style.Widget_App_Dialog)
            .setView(dialogView)
            .setCancelable(true)
            .create()

        val btnWatchAd = dialogView.findViewById<View>(R.id.btnWatchAd)
        val btnMaybeLater = dialogView.findViewById<View>(R.id.btnMaybeLater)

        btnWatchAd.setClickFeedback()
        btnMaybeLater.setClickFeedback()

        btnWatchAd.setOnClickListener {
            dialog.dismiss()
            onConfirm()
        }
        btnMaybeLater.setOnClickListener {
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun updatePremiumUI() {
        val totalTasksCount = viewModel.allTasks.value?.size ?: 0
        val maxLimit = 10
        if (viewModel.isPremium) {
            binding.premiumCard.visibility = View.GONE
            binding.tvProgressPercent.text = "Premium Workspace"
            binding.progressTasks.max = 100
            binding.progressTasks.progress = 100
            binding.progressTasks.progressTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.secondary)
            )
        } else {
            binding.premiumCard.visibility = View.VISIBLE
            if (!viewModel.canAddTask()) {
                binding.btnUnlockPremium.text = "👑 Limit Reached"
            } else {
                binding.btnUnlockPremium.text = "👑 Go Premium"
            }
            
            binding.tvProgressPercent.text = "$totalTasksCount / $maxLimit Tasks Used"
            binding.progressTasks.max = maxLimit
            binding.progressTasks.progress = totalTasksCount.coerceAtMost(maxLimit)
            
            val progressColor = if (totalTasksCount >= maxLimit) R.color.error else R.color.primary
            binding.progressTasks.progressTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this, progressColor)
            )
        }
    }

    override fun onDestroy() {
        if (::binding.isInitialized) {
            binding.adView.destroy()
        }
        if (::networkMonitor.isInitialized) {
            networkMonitor.unregister()
        }
        super.onDestroy()
    }
}
