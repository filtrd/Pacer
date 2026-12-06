package com.filtrd.pacer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.provider.Settings
import android.graphics.Color
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("pacer", MODE_PRIVATE) }
    private val accentColor: Int
        get() = when (prefs.getString("accentColor", "terracotta")) {
            "blue" -> Color.rgb(76, 120, 168)
            "green" -> Color.rgb(91, 133, 91)
            "purple" -> Color.rgb(135, 105, 170)
            "teal" -> Color.rgb(55, 137, 135)
            "rose" -> Color.rgb(184, 105, 120)
            else -> Color.rgb(163, 101, 80)
        }
    private val darkTheme get() = prefs.getBoolean("darkTheme", false)
    private val pageBackground get() = if (darkTheme) Color.rgb(23, 26, 28) else Color.WHITE
    private val primaryText get() = if (darkTheme) Color.rgb(239, 235, 231) else Color.rgb(45, 50, 52)
    private val secondaryText get() = if (darkTheme) Color.rgb(164, 177, 182) else Color.rgb(90, 105, 108)
    private val valueText get() = if (darkTheme) Color.rgb(211, 219, 221) else Color.rgb(65, 73, 76)
    private val mutedText get() = if (darkTheme) Color.rgb(137, 149, 154) else Color.GRAY
    private val controlSurface get() = if (darkTheme) Color.rgb(47, 53, 56) else Color.rgb(239, 241, 242)
    private val activeTrackColor get() = if (darkTheme) Color.rgb(83, 94, 99) else Color.rgb(210, 215, 217)
    private val dragHighlight get() = if (darkTheme) Color.rgb(73, 52, 45) else Color.rgb(248, 237, 232)
    private val sliderThumbColor get() = if (darkTheme) Color.rgb(143, 169, 184) else Color.rgb(83, 107, 120)
    private lateinit var timeEnabled: CheckBox
    private lateinit var distanceEnabled: CheckBox
    private lateinit var announceTime: CheckBox
    private lateinit var announceDistance: CheckBox
    private lateinit var announcePace: CheckBox
    private lateinit var announceSplit: CheckBox
    private lateinit var announcementOrderContainer: LinearLayout
    private var announcementOrder = mutableListOf("time", "split", "distance", "pace")
    private lateinit var paceTargetEnabled: CheckBox
    private lateinit var detectStopping: CheckBox
    private lateinit var unitOptions: RadioGroup
    private lateinit var themeOptions: RadioGroup
    private lateinit var accentOptions: LinearLayout
    private var distanceUnit = "km"
    private lateinit var timeSlider: SeekBar
    private lateinit var distanceSlider: SeekBar
    private lateinit var paceTargetMinutes: NumberPicker
    private lateinit var paceTargetSeconds: NumberPicker
    private lateinit var timeValue: TextView
    private lateinit var distanceValue: TextView
    private lateinit var paceTargetUnit: TextView
    private lateinit var startButton: Button
    private lateinit var runPrompt: TextView
    private lateinit var stopButton: Button
    private lateinit var receiver: BroadcastReceiver
    private lateinit var runContent: android.widget.FrameLayout
    private lateinit var settingsPanel: ScrollView
    private lateinit var settingsNotice: TextView
    private lateinit var pageButton: ImageButton
    private var showingSettings = false
    private var waitingForLocationSettings = false

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = pageBackground
        window.navigationBarColor = pageBackground
        if (Build.VERSION.SDK_INT >= 23) window.decorView.systemUiVisibility =
            if (darkTheme) 0 else (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
        buildScreen()
        if (savedInstanceState?.getBoolean("showingSettings") == true) showSettings(true)
        if (savedInstanceState == null) checkLocationOnLaunch()
        receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == RunService.ACTION_STATE) {
                    val running = intent.getBooleanExtra("running", false)
                    val paused = intent.getBooleanExtra("paused", false)
                    updateButtons(running, paused)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("showingSettings", showingSettings)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (waitingForLocationSettings && isGpsEnabled()) {
            waitingForLocationSettings = false
            startRun()
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(RunService.ACTION_STATE)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
        updateButtons(prefs.getBoolean("running", false), prefs.getBoolean("paused", false))
    }

    override fun onStop() {
        unregisterReceiver(receiver)
        super.onStop()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(44), dp(24), dp(56))
            setBackgroundColor(pageBackground)
        }
        setContentView(root)
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("Pacer", 30f, primaryText))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            pageButton = ImageButton(this@MainActivity).apply {
                setImageResource(R.drawable.ic_settings)
                imageTintList = android.content.res.ColorStateList.valueOf(primaryText)
                background = null
                contentDescription = "Settings"
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setOnClickListener { showSettings(!showingSettings) }
            }
            addView(pageButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        })
        runContent = android.widget.FrameLayout(this)
        settingsPanel = ScrollView(this).apply {
            visibility = View.GONE
            isFillViewport = true
        }
        root.addView(runContent, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(settingsPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        buildRunScreen()
        buildSettingsScreen()
        root.addView(stopButton, LinearLayout.LayoutParams(dp(150), dp(64)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(8)
        })

        startButton.setOnClickListener {
            if (prefs.getBoolean("running", false)) {
                val action = if (prefs.getBoolean("paused", false)) RunService.ACTION_RESUME else RunService.ACTION_PAUSE
                startService(Intent(this, RunService::class.java).setAction(action))
            } else startRun()
        }
        stopButton.setOnClickListener {
            if (prefs.getBoolean("running", false)) {
                AlertDialog.Builder(this)
                    .setTitle("End run?")
                    .setMessage("Are you sure you want to end this run?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("End Run") { _, _ ->
                        startService(Intent(this, RunService::class.java).setAction(RunService.ACTION_STOP))
                    }
                    .show()
            }
        }
    }

    private fun buildRunScreen() {
        runContent.addView(label("LETS RUN", 12f, secondaryText).apply {
            letterSpacing = 0.18f
            setPadding(0, dp(2), 0, dp(28))
        }, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        ))
        runPrompt = label("Ready?", 15f, secondaryText).apply {
            gravity = Gravity.CENTER
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            translationY = -dp(120).toFloat()
        }
        runContent.addView(runPrompt)
        startButton = button("Start").apply {
            background = oval(accentColor)
            layoutParams = android.widget.FrameLayout.LayoutParams(dp(180), dp(180), Gravity.CENTER)
        }
        stopButton = button("End Run").apply {
            visibility = View.INVISIBLE
            layoutParams = LinearLayout.LayoutParams(dp(150), dp(64))
        }
        runContent.addView(startButton)
    }

    private fun buildSettingsScreen() {
        val settingsContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        settingsPanel.addView(settingsContent)
        settingsContent.addView(label("SETTINGS", 12f, secondaryText).apply {
            letterSpacing = 0.18f
            setPadding(0, dp(2), 0, dp(28))
        })
        settingsNotice = label("Settings cannot be changed while a run is in progress.", 13f, accentColor).apply {
            visibility = View.GONE
            setPadding(0, 0, 0, dp(16))
        }
        settingsContent.addView(settingsNotice)
        section(settingsContent, "Appearance", "Choose between the light and dark app themes.")
        themeOptions = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            val light = RadioButton(this@MainActivity).apply {
                text = "Light theme"
                setTextColor(primaryText)
                id = View.generateViewId()
                styleChoice(this)
            }
            val dark = RadioButton(this@MainActivity).apply {
                text = "Dark theme"
                setTextColor(primaryText)
                id = View.generateViewId()
                styleChoice(this)
            }
            addView(light, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(dark, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            check(if (darkTheme) dark.id else light.id)
            setOnCheckedChangeListener { _, checkedId ->
                val useDarkTheme = checkedId == dark.id
                if (useDarkTheme != darkTheme) {
                    prefs.edit().putBoolean("darkTheme", useDarkTheme).apply()
                    recreate()
                }
            }
        }
        settingsContent.addView(themeOptions)
        val accentNames = linkedMapOf(
            "terracotta" to ("Terracotta" to Color.rgb(163, 101, 80)),
            "blue" to ("Blue" to Color.rgb(76, 120, 168)),
            "green" to ("Green" to Color.rgb(91, 133, 91)),
            "purple" to ("Purple" to Color.rgb(135, 105, 170)),
            "teal" to ("Teal" to Color.rgb(55, 137, 135)),
            "rose" to ("Rose" to Color.rgb(184, 105, 120))
        )
        val selectedAccent = prefs.getString("accentColor", "terracotta") ?: "terracotta"
        accentOptions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            accentNames.forEach { (key, option) ->
                val (name, color) = option
                val swatch = View(this@MainActivity).apply {
                    contentDescription = name
                    isClickable = true
                    isFocusable = true
                    isSelected = key == selectedAccent
                    background = GradientDrawable().apply {
                        setColor(color)
                        cornerRadius = dp(8).toFloat()
                        setStroke(dp(if (key == selectedAccent) 3 else 1),
                            if (key == selectedAccent) primaryText else secondaryText)
                    }
                    setOnClickListener {
                        if (key != prefs.getString("accentColor", "terracotta")) {
                            prefs.edit().putString("accentColor", key).apply()
                            recreate()
                        }
                    }
                }
                addView(swatch, LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                    marginEnd = dp(12)
                })
            }
        }
        settingsContent.addView(label("Accent colour", 14f, secondaryText).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(8))
        })
        settingsContent.addView(accentOptions)
        addSectionSpacing(accentOptions)
        section(settingsContent, "Distance Units", "Choose whether distances and pace are measured per kilometre or mile.")
        distanceUnit = prefs.getString("distanceUnit", "km") ?: "km"
        unitOptions = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            val km = RadioButton(this@MainActivity).apply { text = "Kilometres"; setTextColor(primaryText); id = View.generateViewId(); styleChoice(this) }
            val miles = RadioButton(this@MainActivity).apply { text = "Miles"; setTextColor(primaryText); id = View.generateViewId(); styleChoice(this) }
            addView(km, RadioGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(24)
            })
            addView(miles)
            check(if (distanceUnit == "miles") miles.id else km.id)
            setOnCheckedChangeListener { group, checkedId ->
                distanceUnit = if (checkedId == miles.id) "miles" else "km"
                prefs.edit().putString("distanceUnit", distanceUnit).apply()
                updateUnitLabels()
            }
        }
        settingsContent.addView(unitOptions)
        addSectionSpacing(unitOptions)
        section(settingsContent, "Pace", "Set your target pace. Enable Pace time under Announcements to hear when your average pace moves away from this target.")
        val initialTarget = prefs.getInt("paceTargetSeconds", 330).coerceIn(180, 600)
        val pickerContext = android.view.ContextThemeWrapper(
            this,
            if (darkTheme) android.R.style.Theme_Material else android.R.style.Theme_Material_Light
        )
        paceTargetMinutes = NumberPicker(pickerContext).apply {
            minValue = 3
            maxValue = 10
            value = initialTarget / 60
            wrapSelectorWheel = false
            descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
        }
        paceTargetSeconds = NumberPicker(pickerContext).apply {
            minValue = 0
            maxValue = 59
            value = initialTarget % 60
            setFormatter { "%02d".format(java.util.Locale.US, it) }
            wrapSelectorWheel = false
            descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
        }
        paceTargetSeconds.maxValue = if (paceTargetMinutes.value == 10) 0 else 59
        styleNumberPicker(paceTargetMinutes)
        styleNumberPicker(paceTargetSeconds)
        paceTargetMinutes.setOnValueChangedListener { _, _, value ->
            paceTargetSeconds.maxValue = if (value == 10) 0 else 59
            if (value == 10) paceTargetSeconds.value = 0
            savePaceTarget()
        }
        paceTargetSeconds.setOnValueChangedListener { _, _, _ -> savePaceTarget() }
        paceTargetUnit = label(paceUnit(), 14f, secondaryText)
        val pacePickers = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(paceTargetMinutes, LinearLayout.LayoutParams(dp(76), dp(112)))
            addView(label(":", 22f, primaryText).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(20), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(paceTargetSeconds, LinearLayout.LayoutParams(dp(76), dp(112)))
            addView(paceTargetUnit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12) })
        }
        settingsContent.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(pacePickers)
        }.also(::addSectionSpacing))
        section(settingsContent, "Run Detection", "When enabled, Pacer automatically pauses when you stop and resumes when you start moving again.")
        detectStopping = CheckBox(this).apply {
            text = "Automatically pause when stopped"
            setTextColor(primaryText)
            styleChoice(this)
            isChecked = prefs.getBoolean("detectStopping", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("detectStopping", checked).apply()
            }
        }
        settingsContent.addView(detectStopping)
        addSectionSpacing(detectStopping)
        section(settingsContent, "Announcements", "Choose which run details are spoken. Drag the handle to change their announcement order.")
        paceTargetEnabled = option("Pace time", "paceTargetEnabled")
        settingsContent.addView(paceTargetEnabled.also(::addSectionSpacing))
        settingsContent.addView(View(this).apply {
            setBackgroundColor(activeTrackColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
                leftMargin = dp(4)
                rightMargin = dp(4)
            }
        })
        announceTime = option("Run time", "announceTime")
        announceDistance = option("Distance", "announceDistance")
        announcePace = option("Avg pace", "announcePace")
        announceSplit = option(if (distanceUnit == "miles") "Last mile" else "Last kilometre", "announceSplit")
        announcementOrder = (prefs.getString("announcementOrder", null)
            ?.split(",") ?: listOf("time", "split", "distance", "pace"))
            .filter { it in listOf("time", "split", "distance", "pace") }
            .distinct().toMutableList()
        for (key in listOf("time", "split", "distance", "pace")) {
            if (key !in announcementOrder) announcementOrder.add(key)
        }
        announcementOrderContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        renderAnnouncementOrder()
        settingsContent.addView(announcementOrderContainer)
        addSectionSpacing(announcementOrderContainer)
        section(settingsContent, "Announcements Intervals", "Choose how often updates are spoken. Time and distance intervals can be used separately or together.")

        timeEnabled = CheckBox(this).apply {
            text = "Time interval"
            setTextColor(primaryText)
            styleChoice(this)
            isChecked = prefs.getBoolean("timeEnabled", true)
        }
        val savedInterval = prefs.getString("timeInterval", "5") ?: "5"
        val savedUnit = prefs.getString("timeUnit", "minutes") ?: "minutes"
        val savedSeconds = savedInterval.toLongOrNull()?.let {
            if (savedUnit == "seconds") it else it * 60
        } ?: savedInterval.split(":").let { parts ->
            (parts.getOrNull(0)?.toLongOrNull() ?: 5L) * 60 +
                (parts.getOrNull(1)?.toLongOrNull() ?: 0L)
        }
        val initialSeconds = ((savedSeconds.coerceIn(30, 900) + 15) / 30 * 30).toInt()
        timeValue = label(formatTimeInterval(initialSeconds), 16f, valueText)
        timeSlider = SeekBar(this).apply {
            progressDrawable = sliderTrack()
            thumbTintList = android.content.res.ColorStateList.valueOf(sliderThumbColor)
            max = 29
            progress = initialSeconds / 30 - 1
        }
        timeSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                timeValue.text = formatTimeInterval((progress + 1) * 30)
                if (fromUser) prefs.edit().putString("timeInterval", formatInterval((progress + 1) * 30)).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        settingsContent.addView(sliderRow(timeEnabled, timeSlider, timeValue).also(::addSectionSpacing))
        timeEnabled.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("timeEnabled", checked).apply()
            updateIntervalControls(prefs.getBoolean("running", false))
        }

        distanceEnabled = CheckBox(this).apply {
            text = "Distance interval"
            setTextColor(primaryText)
            styleChoice(this)
            isChecked = prefs.getBoolean("distanceEnabled", true)
        }
        val savedDistance = (prefs.getString("distanceInterval", "1") ?: "1")
            .toFloatOrNull()?.coerceIn(0.5f, 10f) ?: 1f
        val initialDistance = (kotlin.math.round(savedDistance * 2) / 2).coerceIn(0.5f, 10f)
        distanceValue = label(formatDistanceInterval(initialDistance), 16f, valueText)
        distanceSlider = SeekBar(this).apply {
            progressDrawable = sliderTrack()
            thumbTintList = android.content.res.ColorStateList.valueOf(sliderThumbColor)
            max = 19
            progress = (initialDistance * 2).toInt() - 1
        }
        distanceSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = (progress + 1) / 2f
                distanceValue.text = formatDistanceInterval(value)
                if (fromUser) prefs.edit().putString("distanceInterval", value.toString()).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        settingsContent.addView(sliderRow(distanceEnabled, distanceSlider, distanceValue).also(::addSectionSpacing))
        distanceEnabled.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("distanceEnabled", checked).apply()
            updateIntervalControls(prefs.getBoolean("running", false))
        }
        updateIntervalControls(prefs.getBoolean("running", false))

        settingsContent.addView(space(24))
    }

    private fun addSectionSpacing(view: View) {
        view.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        }
    }

    private fun section(root: LinearLayout, title: String, description: String) {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(4), dp(6), dp(4))
            background = rounded(controlSurface, 12)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
                bottomMargin = dp(10)
            }
        }
        header.addView(label(title.uppercase(java.util.Locale.ROOT), 12f, valueText).apply {
            letterSpacing = 0.08f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(label("ⓘ", 20f, secondaryText).apply {
            gravity = Gravity.CENTER
            contentDescription = "About $title"
            isClickable = true
            isFocusable = true
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(title)
                    .setMessage(description)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        root.addView(header)
    }

    private fun showSettings(show: Boolean) {
        showingSettings = show
        runContent.visibility = if (show) View.GONE else View.VISIBLE
        settingsPanel.visibility = if (show) View.VISIBLE else View.GONE
        pageButton.setImageResource(if (show) R.drawable.ic_back else R.drawable.ic_settings)
        pageButton.contentDescription = if (show) "Back to run" else "Settings"
        stopButton.visibility = if (show || !prefs.getBoolean("running", false)) View.INVISIBLE else View.VISIBLE
    }

    private fun announcementCheck(key: String) = when (key) {
        "time" -> announceTime
        "split" -> announceSplit
        "distance" -> announceDistance
        else -> announcePace
    }

    private fun renderAnnouncementOrder() {
        announcementOrderContainer.removeAllViews()
        announcementOrder.forEach { key ->
            val check = announcementCheck(key)
            (check.parent as? ViewGroup)?.removeView(check)
            val handle = label("⠿", 24f, secondaryText).apply {
                gravity = Gravity.CENTER
                contentDescription = "Drag to reorder"
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(check, LinearLayout.LayoutParams(0, dp(48), 1f))
                addView(handle, LinearLayout.LayoutParams(dp(48), dp(48)))
                tag = key
            }
            var dragStartY = 0f
            var dragging = false
            handle.setOnLongClickListener {
                if (!handle.isEnabled) return@setOnLongClickListener false
                handle.parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                row.alpha = 0.65f
                row.background = rounded(dragHighlight, 10)
                true
            }
            handle.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        if (!handle.isEnabled) return@setOnTouchListener false
                        dragStartY = event.rawY
                        handle.parent?.requestDisallowInterceptTouchEvent(true)
                        false
                    }
                    MotionEvent.ACTION_MOVE -> if (dragging) {
                        row.translationY = event.rawY - dragStartY
                        true
                    } else false
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                        val centerY = row.top + row.height / 2f + row.translationY
                        var target = announcementOrderContainer.childCount
                        for (i in 0 until announcementOrderContainer.childCount) {
                            val other = announcementOrderContainer.getChildAt(i)
                            if (other !== row && centerY < other.top + other.height / 2f) {
                                target = i
                                break
                            }
                        }
                        row.translationY = 0f
                        row.alpha = 1f
                        row.background = null
                        dragging = false
                        handle.parent?.requestDisallowInterceptTouchEvent(false)
                        moveAnnouncementTo(key, target)
                        true
                    } else {
                        handle.parent?.requestDisallowInterceptTouchEvent(false)
                        false
                    }
                    else -> false
                }
            }
            announcementOrderContainer.addView(row)
        }
    }

    private fun moveAnnouncementTo(key: String, target: Int) {
        val index = announcementOrder.indexOf(key)
        if (index < 0) return
        val destination = (if (index < target) target - 1 else target)
            .coerceIn(0, announcementOrder.lastIndex)
        if (index == destination) return
        announcementOrder.removeAt(index)
        announcementOrder.add(destination, key)
        prefs.edit().putString("announcementOrder", announcementOrder.joinToString(",")).apply()
        if (prefs.getBoolean("running", false)) {
            startService(Intent(this, RunService::class.java).setAction(RunService.ACTION_ORDER)
                .putStringArrayListExtra("announcementOrder", ArrayList(announcementOrder)))
        }
        renderAnnouncementOrder()
    }

    private fun paceUnit() = if (distanceUnit == "miles") " /mile" else " /km"

    private fun selectedPaceTargetSeconds() = paceTargetMinutes.value * 60 + paceTargetSeconds.value

    private fun formatDistanceInterval(value: Float) =
        "%.1f %s".format(java.util.Locale.US, value, if (distanceUnit == "miles") "miles" else "km")

    private fun formatTimeInterval(seconds: Int) = "${formatInterval(seconds)} min"

    private fun updateUnitLabels() {
        distanceValue.text = formatDistanceInterval((distanceSlider.progress + 1) / 2f)
        paceTargetUnit.text = paceUnit()
        announceSplit.text = if (distanceUnit == "miles") "Last mile" else "Last kilometre"
    }

    private fun formatInterval(seconds: Int): String =
        "%02d:%02d".format(java.util.Locale.US, seconds / 60, seconds % 60)

    private fun option(text: String, key: String) = CheckBox(this).apply {
        this.text = text
        setTextColor(primaryText)
        styleChoice(this)
        isChecked = prefs.getBoolean(key, true)
        setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(key, checked).apply()
        }
    }

    private fun styleNumberPicker(picker: NumberPicker) {
        for (i in 0 until picker.childCount) {
            (picker.getChildAt(i) as? EditText)?.setTextColor(primaryText)
        }
    }

    private fun savePaceTarget() {
        if (::paceTargetMinutes.isInitialized && ::paceTargetSeconds.isInitialized) {
            prefs.edit().putInt("paceTargetSeconds", selectedPaceTargetSeconds()).apply()
        }
    }

    private fun styleChoice(view: android.widget.CompoundButton) {
        view.buttonTintList = android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(accentColor, controlSurface)
        )
    }

    private fun sliderTrack(): LayerDrawable {
        val background = GradientDrawable().apply {
            setColor(controlSurface)
            cornerRadius = dp(5).toFloat()
        }
        val progress = GradientDrawable().apply {
            setColor(accentColor)
            cornerRadius = dp(5).toFloat()
        }
        val clippedProgress = ClipDrawable(progress, Gravity.START, ClipDrawable.HORIZONTAL)
        return LayerDrawable(arrayOf(background, clippedProgress)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
            setLayerHeight(0, dp(10))
            setLayerHeight(1, dp(10))
            setLayerGravity(0, Gravity.CENTER_VERTICAL)
            setLayerGravity(1, Gravity.CENTER_VERTICAL)
        }
    }

    private fun sliderRow(check: CheckBox, slider: SeekBar, value: TextView) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(check, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                value.gravity = Gravity.END or Gravity.CENTER_VERTICAL
                addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
            })
            addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        }

    private fun startRun() {
        val intervalSeconds = (timeSlider.progress + 1) * 30L
        val kilometres = (distanceSlider.progress + 1) / 2f
        if ((timeEnabled.isChecked && intervalSeconds <= 0) ||
            (distanceEnabled.isChecked && kilometres <= 0f) ||
            (!timeEnabled.isChecked && !distanceEnabled.isChecked && !paceTargetEnabled.isChecked && !announceSplit.isChecked) ||
            (!announceTime.isChecked && !announceDistance.isChecked && !announcePace.isChecked && !announceSplit.isChecked && !paceTargetEnabled.isChecked)
        ) {
            Toast.makeText(this, "Set a valid interval and select something to announce.", Toast.LENGTH_SHORT).show()
            return
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            val permissions = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            requestPermissions(permissions.toTypedArray(), 1)
            return
        }
        if (!isGpsEnabled()) {
            AlertDialog.Builder(this)
                .setTitle("Location is turned off")
                .setMessage("Pacer needs GPS enabled to measure distance and pace.")
                .setPositiveButton("Open settings") { _, _ ->
                    waitingForLocationSettings = true
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        prefs.edit()
            .putString("distanceUnit", distanceUnit)
            .putBoolean("timeEnabled", timeEnabled.isChecked)
            .putBoolean("distanceEnabled", distanceEnabled.isChecked)
            .putBoolean("announceTime", announceTime.isChecked)
            .putBoolean("announceDistance", announceDistance.isChecked)
            .putBoolean("announcePace", announcePace.isChecked)
            .putBoolean("announceSplit", announceSplit.isChecked)
            .putBoolean("paceTargetEnabled", paceTargetEnabled.isChecked)
            .putBoolean("detectStopping", detectStopping.isChecked)
            .putInt("paceTargetSeconds", selectedPaceTargetSeconds())
            .putString("timeInterval", formatInterval(intervalSeconds.toInt()))
            .remove("timeUnit")
            .putString("distanceInterval", kilometres.toString())
            .apply()
        val intent = Intent(this, RunService::class.java).setAction(RunService.ACTION_START)
            .putExtra("timeEnabled", timeEnabled.isChecked)
            .putExtra("timeSeconds", intervalSeconds)
            .putExtra("distanceEnabled", distanceEnabled.isChecked)
            .putExtra("distanceKm", kilometres)
            .putExtra("distanceMiles", distanceUnit == "miles")
            .putExtra("announceTime", announceTime.isChecked)
            .putExtra("announceDistance", announceDistance.isChecked)
            .putExtra("announcePace", announcePace.isChecked)
            .putExtra("announceSplit", announceSplit.isChecked)
            .putStringArrayListExtra("announcementOrder", ArrayList(announcementOrder))
            .putExtra("paceTargetEnabled", paceTargetEnabled.isChecked)
            .putExtra("detectStopping", detectStopping.isChecked)
            .putExtra("paceTargetSeconds", selectedPaceTargetSeconds())
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 1 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            startRun()
        } else if (requestCode == 1) {
            Toast.makeText(this, "Precise location permission is needed to measure pace and distance.", Toast.LENGTH_LONG).show()
        } else if (requestCode == 2 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            promptForGpsIfDisabled()
        }
    }

    private fun checkLocationOnLaunch() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            val permissions = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            requestPermissions(permissions.toTypedArray(), 2)
        } else {
            promptForGpsIfDisabled()
        }
    }

    private fun promptForGpsIfDisabled() {
        if (!isGpsEnabled()) {
            AlertDialog.Builder(this)
                .setTitle("Location is turned off")
                .setMessage("Pacer needs GPS enabled to measure distance and pace.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun isGpsEnabled() =
        (getSystemService(LOCATION_SERVICE) as LocationManager).isProviderEnabled(LocationManager.GPS_PROVIDER)

    private fun updateIntervalControls(running: Boolean) {
        val timeActive = !running && timeEnabled.isChecked
        val distanceActive = !running && distanceEnabled.isChecked
        timeSlider.isEnabled = timeActive
        timeSlider.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(if (timeActive) activeTrackColor else controlSurface)
        timeValue.isEnabled = timeActive
        timeValue.setTextColor(if (timeActive) valueText else mutedText)
        distanceSlider.isEnabled = distanceActive
        distanceSlider.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(if (distanceActive) activeTrackColor else controlSurface)
        distanceValue.isEnabled = distanceActive
        distanceValue.setTextColor(if (distanceActive) valueText else mutedText)
    }

    private fun updateButtons(running: Boolean, paused: Boolean) {
        settingsNotice.visibility = if (running) View.VISIBLE else View.GONE
        startButton.text = when {
            running && !paused -> "Pause"
            running && paused -> "Resume"
            else -> "Start"
        }
        runPrompt.text = if (running) "Just run" else "Ready?"
        timeEnabled.isEnabled = !running
        timeEnabled.setTextColor(if (running) mutedText else primaryText)
        distanceEnabled.isEnabled = !running
        distanceEnabled.setTextColor(if (running) mutedText else primaryText)
        updateIntervalControls(running)
        paceTargetEnabled.isEnabled = !running
        paceTargetEnabled.setTextColor(if (running) mutedText else primaryText)
        detectStopping.isEnabled = !running
        detectStopping.setTextColor(if (running) mutedText else primaryText)
        announceTime.isEnabled = !running
        announceDistance.isEnabled = !running
        announcePace.isEnabled = !running
        announceSplit.isEnabled = !running
        for (i in 0 until announcementOrderContainer.childCount) {
            val row = announcementOrderContainer.getChildAt(i) as? LinearLayout ?: continue
            val check = row.getChildAt(0) as? CheckBox ?: continue
            val handle = row.getChildAt(1)
            check.isEnabled = !running
            check.setTextColor(if (running) mutedText else primaryText)
            handle.isEnabled = !running
            (handle as? TextView)?.setTextColor(if (running) mutedText else secondaryText)
        }
        paceTargetMinutes.isEnabled = !running
        paceTargetSeconds.isEnabled = !running
        themeOptions.isEnabled = !running
        for (i in 0 until themeOptions.childCount) {
            val choice = themeOptions.getChildAt(i) as? RadioButton ?: continue
            choice.isEnabled = !running
            choice.setTextColor(if (running) mutedText else primaryText)
        }
        accentOptions.isEnabled = !running
        for (i in 0 until accentOptions.childCount) {
            accentOptions.getChildAt(i).isEnabled = !running
        }
        unitOptions.isEnabled = !running
        for (i in 0 until unitOptions.childCount) {
            val choice = unitOptions.getChildAt(i) as? RadioButton ?: continue
            choice.isEnabled = !running
            choice.setTextColor(if (running) mutedText else primaryText)
        }
        stopButton.text = "End Run"
        stopButton.isEnabled = running
        stopButton.visibility = if (running && !showingSettings) View.VISIBLE else View.INVISIBLE
    }

    private fun button(value: String) = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 16f
        setTextColor(Color.WHITE)
        background = rounded(accentColor, 14)
        setPadding(0, dp(16), 0, dp(16))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(80)).apply {
            bottomMargin = dp(10)
        }
    }

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    private fun space(height: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(height))
    }

    private fun rounded(color: Int, radius: Int) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun oval(color: Int) = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.OVAL
        setColor(color)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}