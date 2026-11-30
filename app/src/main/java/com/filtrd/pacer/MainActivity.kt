package com.filtrd.pacer

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("pacer", MODE_PRIVATE) }
    private lateinit var timeEnabled: CheckBox
    private lateinit var distanceEnabled: CheckBox
    private lateinit var timeInput: EditText
    private lateinit var timeUnit: Spinner
    private lateinit var distanceInput: EditText
    private lateinit var timeStat: TextView
    private lateinit var distanceStat: TextView
    private lateinit var paceStat: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var receiver: BroadcastReceiver

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(16, 18, 20)
        window.navigationBarColor = Color.rgb(16, 18, 20)
        buildScreen()
        receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    RunService.ACTION_UPDATE -> {
                        timeStat.text = intent.getStringExtra("time") ?: "00:00"
                        distanceStat.text = intent.getStringExtra("distance") ?: "0.00 km"
                        paceStat.text = intent.getStringExtra("pace") ?: "--:-- /km"
                    }
                    RunService.ACTION_STATE -> {
                        val running = intent.getBooleanExtra("running", false)
                        val paused = intent.getBooleanExtra("paused", false)
                        updateButtons(running, paused)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(RunService.ACTION_UPDATE)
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
            setPadding(dp(24), dp(28), dp(24), dp(24))
            setBackgroundColor(Color.rgb(16, 18, 20))
        }
        setContentView(root)
        root.addView(label("Pacer", 30f, Color.WHITE))
        root.addView(label("RUN", 12f, Color.rgb(128, 203, 196)).apply {
            letterSpacing = 0.18f
            setPadding(0, dp(2), 0, dp(28))
        })

        val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        timeStat = stat(stats, "00:00", "TIME")
        distanceStat = stat(stats, "0.00 km", "DISTANCE")
        paceStat = stat(stats, "--:-- /km", "AVG PACE")
        root.addView(stats)
        root.addView(space(32))
        root.addView(label("ANNOUNCEMENTS", 12f, Color.LTGRAY))

        timeEnabled = CheckBox(this).apply {
            text = "Every"
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean("timeEnabled", true)
        }
        timeInput = input(prefs.getString("timeInterval", "5") ?: "5")
        timeUnit = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, listOf("minutes", "seconds")).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(if (prefs.getString("timeUnit", "minutes") == "seconds") 1 else 0)
        }
        root.addView(intervalRow(timeEnabled, timeInput, timeUnit))

        distanceEnabled = CheckBox(this).apply {
            text = "Every"
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean("distanceEnabled", true)
        }
        distanceInput = input(prefs.getString("distanceInterval", "1") ?: "1")
        root.addView(intervalRow(distanceEnabled, distanceInput, label("km", 16f, Color.WHITE).apply {
            gravity = Gravity.CENTER_VERTICAL
        }))
        root.addView(space(24))

        startButton = button("Start")
        stopButton = button("Stop").apply { isEnabled = false }
        root.addView(startButton)
        root.addView(stopButton)

        startButton.setOnClickListener {
            if (prefs.getBoolean("running", false)) {
                val action = if (prefs.getBoolean("paused", false)) RunService.ACTION_RESUME else RunService.ACTION_PAUSE
                startService(Intent(this, RunService::class.java).setAction(action))
            } else startRun()
        }
        stopButton.setOnClickListener {
            if (prefs.getBoolean("running", false)) {
                startService(Intent(this, RunService::class.java).setAction(RunService.ACTION_STOP))
            } else {
                prefs.edit().putBoolean("hasStats", false).apply()
                timeStat.text = "00:00"
                distanceStat.text = "0.00 km"
                paceStat.text = "--:-- /km"
                updateButtons(false, false)
            }
        }
    }

    private fun intervalRow(check: CheckBox, input: EditText, unit: View) =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(check)
            addView(input, LinearLayout.LayoutParams(dp(76), dp(48)).apply {
                leftMargin = dp(12)
                rightMargin = dp(8)
            })
            addView(unit, LinearLayout.LayoutParams(dp(110), dp(48)))
        }

    private fun startRun() {
        val intervalValue = timeInput.text.toString().toLongOrNull() ?: 0
        val intervalSeconds = intervalValue * if (timeUnit.selectedItemPosition == 1) 1 else 60
        val kilometres = distanceInput.text.toString().toFloatOrNull() ?: 0f
        if ((timeEnabled.isChecked && intervalValue <= 0) ||
            (distanceEnabled.isChecked && kilometres <= 0f) ||
            (!timeEnabled.isChecked && !distanceEnabled.isChecked)
        ) {
            Toast.makeText(this, "Set at least one valid interval.", Toast.LENGTH_SHORT).show()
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
        prefs.edit()
            .putBoolean("hasStats", true)
            .putBoolean("timeEnabled", timeEnabled.isChecked)
            .putBoolean("distanceEnabled", distanceEnabled.isChecked)
            .putString("timeInterval", timeInput.text.toString())
            .putString("timeUnit", if (timeUnit.selectedItemPosition == 1) "seconds" else "minutes")
            .putString("distanceInterval", distanceInput.text.toString())
            .apply()
        val intent = Intent(this, RunService::class.java).setAction(RunService.ACTION_START)
            .putExtra("timeEnabled", timeEnabled.isChecked)
            .putExtra("timeSeconds", intervalSeconds)
            .putExtra("distanceEnabled", distanceEnabled.isChecked)
            .putExtra("distanceKm", kilometres)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 1 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            startRun()
        } else if (requestCode == 1) {
            Toast.makeText(this, "Precise location permission is needed to measure pace and distance.", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateButtons(running: Boolean, paused: Boolean) {
        startButton.text = when {
            running && !paused -> "Pause"
            running && paused -> "Resume"
            else -> "Start"
        }
        val hasStats = prefs.getBoolean("hasStats", false)
        stopButton.text = if (running || !hasStats) "Stop" else "Clear"
        stopButton.isEnabled = running || hasStats
    }

    private fun stat(parent: LinearLayout, value: String, caption: String): TextView {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(8), 0)
        }
        val number = label(value, 20f, Color.WHITE)
        column.addView(number)
        column.addView(label(caption, 10f, Color.GRAY))
        parent.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return number
    }

    private fun input(value: String) = EditText(this).apply {
        setSingleLine()
        setText(value)
        setTextColor(Color.WHITE)
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        textSize = 16f
        setPadding(dp(10), 0, dp(10), 0)
        setBackgroundColor(Color.rgb(38, 42, 45))
    }

    private fun button(value: String) = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 16f
        setTextColor(Color.WHITE)
        backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(48, 65, 65))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply {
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

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}