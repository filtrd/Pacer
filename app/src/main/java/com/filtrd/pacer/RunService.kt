package com.filtrd.pacer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import java.util.Locale

class RunService : Service(), LocationListener {
    private data class RunMetrics(
        val elapsedMillis: Long,
        val distanceUnits: Double,
        val paceSeconds: Double
    )

    private data class DisplayUpdate(
        val time: String,
        val elapsed: String,
        val paused: String,
        val distance: String,
        val pace: String,
        val splits: List<String>
    )

    private fun metrics(): RunMetrics {
        val elapsedMillis = elapsed()
        val distanceUnits = distance / distanceUnitMetres()
        val paceSeconds = if (distanceUnits > 0.02) elapsedMillis / 1000.0 / distanceUnits else 0.0
        return RunMetrics(elapsedMillis, distanceUnits, paceSeconds)
    }
    companion object {
        const val ACTION_START = "com.filtrd.pacer.START"
        const val ACTION_PAUSE = "com.filtrd.pacer.PAUSE"
        const val ACTION_RESUME = "com.filtrd.pacer.RESUME"
        const val ACTION_STOP = "com.filtrd.pacer.STOP"
        const val ACTION_ORDER = "com.filtrd.pacer.ORDER"
        const val ACTION_UPDATE = "com.filtrd.pacer.UPDATE"
        const val ACTION_STATE = "com.filtrd.pacer.STATE"
        private const val CHANNEL_ID = "pacer_run"
        private const val NOTIFICATION_ID = 1
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var locationManager: LocationManager
    private var tts: TextToSpeech? = null
    private lateinit var audioManager: AudioManager
    private lateinit var audioFocusRequest: AudioFocusRequest
    private var ttsReady = false
    private val pendingStatusMessages = mutableListOf<Pair<String, String>>()
    private var sessionActive = false
    private var stopAfterEndAnnouncement = false
    private var running = false
    private var paused = false
    private var startTime = 0L
    private var runStartedAt = 0L
    private var elapsedBeforePause = 0L
    private var distance = 0.0
    private var lastLocation: Location? = null
    private var timeInterval = 0L
    private var distanceInterval = 0.0
    private var distanceMiles = false
    private var announceTime = true
    private var announceDistance = true
    private var announcePace = true
    private var announceSplit = true
    private var announcementOrder = listOf("time", "split", "distance", "pace")
    private var paceTargetEnabled = false
    private var detectStopping = true
    private var autoPaused = false
    private var stationarySince = 0L
    private var paceTargetSeconds = 330
    private var lastPaceStatus = 0
    private var nextTime = 0L
    private var nextDistance = 0.0
    private var nextSplitDistance = 0.0
    private var lastSplitElapsed = 0L
    private val pendingSplitAnnouncements = mutableListOf<String>()
    private var lastLocationElapsed = 0L
    private var lastNotificationStatus: String? = null
    private var lastUpdateBroadcast: DisplayUpdate? = null
    private val splitHistory = mutableListOf<String>()
    private var completedSplits = 0

    private val ticker = object : Runnable {
        override fun run() {
            if (!running && !paused) return
            if (running) checkAnnouncements()
            updateDisplay()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val speechAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(speechAttributes)
            .setOnAudioFocusChangeListener { }
            .build()
        createChannel()
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.getDefault()
                tts?.setAudioAttributes(speechAttributes)
                tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        abandonAudioFocus()
                        if (utteranceId == "pacer_run_ended" && stopAfterEndAnnouncement) stopSelf()
                    }
                    override fun onError(utteranceId: String?) {
                        abandonAudioFocus()
                        if (utteranceId == "pacer_run_ended" && stopAfterEndAnnouncement) stopSelf()
                    }
                })
                pendingStatusMessages.toList().forEachIndexed { index, (message, utteranceId) ->
                    audioManager.requestAudioFocus(audioFocusRequest)
                    tts?.speak(message, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, utteranceId)
                }
                pendingStatusMessages.clear()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                timeInterval = if (intent.getBooleanExtra("timeEnabled", false))
                    intent.getLongExtra("timeSeconds", 300) * 1000L else 0L
                distanceMiles = intent.getBooleanExtra("distanceMiles", false)
                distanceInterval = if (intent.getBooleanExtra("distanceEnabled", false))
                    intent.getFloatExtra("distanceKm", 1f).toDouble() * if (distanceMiles) 1609.344 else 1000.0 else 0.0
                announceTime = intent.getBooleanExtra("announceTime", true)
                announceDistance = intent.getBooleanExtra("announceDistance", true)
                announcePace = intent.getBooleanExtra("announcePace", true)
                announceSplit = intent.getBooleanExtra("announceSplit", true)
                announcementOrder = intent.getStringArrayListExtra("announcementOrder")
                    ?.filter { it in listOf("time", "split", "distance", "pace") }
                    ?.distinct() ?: listOf("time", "split", "distance", "pace")
                paceTargetEnabled = intent.getBooleanExtra("paceTargetEnabled", false)
                detectStopping = intent.getBooleanExtra("detectStopping", true)
                paceTargetSeconds = intent.getIntExtra("paceTargetSeconds", 330).coerceIn(180, 600)
                startForeground(NOTIFICATION_ID, notification("Waiting for GPS"))
                beginRun()
            }
            ACTION_ORDER -> {
                announcementOrder = intent.getStringArrayListExtra("announcementOrder")
                    ?.filter { it in listOf("time", "split", "distance", "pace") }
                    ?.distinct() ?: announcementOrder
            }
            ACTION_PAUSE -> pauseRun()
            ACTION_RESUME -> resumeRun()
            ACTION_STOP -> {
                stopAfterEndAnnouncement = true
                finishRun()
                stopForeground(STOP_FOREGROUND_REMOVE)
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
                lastNotificationStatus = null
                if (!ttsReady && pendingStatusMessages.none { it.second == "pacer_run_ended" }) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun beginRun() {
        distance = 0.0
        elapsedBeforePause = 0L
        startTime = SystemClock.elapsedRealtime()
        runStartedAt = startTime
        nextTime = timeInterval
        nextDistance = distanceInterval
        nextSplitDistance = distanceUnitMetres()
        lastSplitElapsed = 0L
        splitHistory.clear()
        pendingSplitAnnouncements.clear()
        lastUpdateBroadcast = null
        completedSplits = 0
        lastPaceStatus = 0
        lastLocation = null
        lastLocationElapsed = 0L
        stationarySince = 0L
        autoPaused = false
        running = true
        paused = false
        sessionActive = true
        requestLocations()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        saveState()
        announceState()
        speakStatus("Run started.")
    }

    private fun requestLocations() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        try {
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, this, Looper.getMainLooper())
        } catch (_: SecurityException) {
            stopSelf()
        }
    }

    private fun pauseRun() {
        if (!running) return
        elapsedBeforePause = elapsed()
        running = false
        paused = true
        autoPaused = false
        locationManager.removeUpdates(this)
        saveState()
        announceState()
        speakStatus("Run paused.")
        updateDisplay()
    }

    private fun resumeRun() {
        if (!paused) return
        startTime = SystemClock.elapsedRealtime()
        running = true
        paused = false
        lastLocation = null
        lastLocationElapsed = elapsedBeforePause
        stationarySince = 0L
        autoPaused = false
        requestLocations()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        saveState()
        announceState()
        speakStatus("Run resumed.")
    }

    private fun finishRun() {
        if (running) elapsedBeforePause = elapsed()
        running = false
        paused = false
        autoPaused = false
        locationManager.removeUpdates(this)
        handler.removeCallbacks(ticker)
        getSharedPreferences("pacer", MODE_PRIVATE).edit()
            .putBoolean("running", false).putBoolean("paused", false).apply()
        announceState()
        updateDisplay()
        if (sessionActive) {
            sessionActive = false
            speakStatus("Run ended.", "pacer_run_ended")
        }
    }

    private fun elapsed() = if (running) elapsedBeforePause + SystemClock.elapsedRealtime() - startTime else elapsedBeforePause

    private fun elapsedTotal() = if (runStartedAt == 0L) 0L else SystemClock.elapsedRealtime() - runStartedAt

    override fun onLocationChanged(location: Location) {
        if (location.hasAccuracy() && location.accuracy > 30f) return
        val previous = lastLocation
        if (previous != null && location.elapsedRealtimeNanos <= previous.elapsedRealtimeNanos) return
        val speed = locationSpeed(location, previous)
        val currentElapsed = elapsed()
        if (updateMovementState(location, speed, currentElapsed) || !running) return
        trackDistance(location, previous, currentElapsed)
        checkAnnouncements()
        updateDisplay()
    }

    private fun locationSpeed(location: Location, previous: Location?): Float =
        if (location.hasSpeed() && location.speed.isFinite() && location.speed >= 0f) {
            location.speed
        } else {
            previous?.let {
                val seconds = (location.elapsedRealtimeNanos - it.elapsedRealtimeNanos) / 1_000_000_000f
                if (seconds > 0f) it.distanceTo(location) / seconds else 0f
            } ?: 0f
        }

    private fun updateMovementState(location: Location, speed: Float, currentElapsed: Long): Boolean {
        if (autoPaused) {
            if (speed >= 1.2f) resumeAutomatically(location)
            else {
                lastLocation = location
                lastLocationElapsed = currentElapsed
            }
            return true
        }
        if (!running) return true
        if (detectStopping && speed < 0.8f) {
            if (stationarySince == 0L) stationarySince = SystemClock.elapsedRealtime()
            if (SystemClock.elapsedRealtime() - stationarySince >= 5000L) {
                pauseAutomatically()
                lastLocation = location
                lastLocationElapsed = currentElapsed
                return true
            }
        } else stationarySince = 0L
        return false
    }

    private fun trackDistance(location: Location, previous: Location?, currentElapsed: Long) {
        val previousDistance = distance
        var segmentMetres = 0f
        if (previous != null) {
            val metres = previous.distanceTo(location)
            if (metres in 0f..100f) {
                distance += metres
                segmentMetres = metres
            }
        }
        val previousElapsed = lastLocationElapsed
        lastLocation = location
        lastLocationElapsed = currentElapsed
        checkSplit(previousDistance, segmentMetres, previousElapsed, currentElapsed)
    }

    private fun pauseAutomatically() {
        if (!running) return
        elapsedBeforePause = elapsed()
        running = false
        paused = true
        autoPaused = true
        stationarySince = 0L
        saveState()
        announceState()
        speakStatus("Run paused.")
        updateDisplay()
    }

    private fun resumeAutomatically(location: Location) {
        if (!autoPaused) return
        startTime = SystemClock.elapsedRealtime()
        running = true
        paused = false
        autoPaused = false
        stationarySince = 0L
        lastLocation = location
        lastLocationElapsed = elapsedBeforePause
        saveState()
        announceState()
        speakStatus("Run resumed.")
        updateDisplay()
    }

    private fun checkAnnouncements() {
        val (timeDue, nextTimeValue) = advanceTimeInterval(elapsed(), timeInterval, nextTime)
        nextTime = nextTimeValue
        val (distanceDue, nextDistanceValue) = advanceDistanceInterval(distance, distanceInterval, nextDistance)
        nextDistance = nextDistanceValue
        if (timeDue || distanceDue || pendingSplitAnnouncements.isNotEmpty()) speakUpdate()
        checkPaceTarget()
    }

    private fun advanceTimeInterval(current: Long, interval: Long, next: Long): Pair<Boolean, Long> {
        if (interval <= 0L || current < next) return false to next
        val missed = (current - next) / interval + 1
        return true to next + missed * interval
    }

    private fun advanceDistanceInterval(current: Double, interval: Double, next: Double): Pair<Boolean, Double> {
        if (interval <= 0.0 || current < next) return false to next
        val missed = kotlin.math.floor((current - next) / interval) + 1.0
        return true to next + missed * interval
    }

    private fun checkSplit(previousDistance: Double, segmentMetres: Float, previousElapsed: Long, currentElapsed: Long) {
        if (segmentMetres <= 0f || distance < nextSplitDistance) return
        val unit = if (distanceMiles) "mile" else "kilometre"
        while (distance >= nextSplitDistance) {
            val fraction = ((nextSplitDistance - previousDistance) / segmentMetres).coerceIn(0.0, 1.0)
            val crossingElapsed = previousElapsed + ((currentElapsed - previousElapsed) * fraction).toLong()
            val splitSeconds = ((crossingElapsed - lastSplitElapsed) / 1000).coerceAtLeast(0)
            completedSplits++
            val splitTime = "%02d:%02d".format(Locale.US, splitSeconds / 60, splitSeconds % 60)
            val splitLabel = if (distanceMiles) "mile" else "km"
            splitHistory.add("$completedSplits $splitLabel  ·  $splitTime")
            if (announceSplit) {
                pendingSplitAnnouncements.add("Last $unit: ${splitSeconds / 60} minutes ${splitSeconds % 60} seconds")
            }
            lastSplitElapsed = crossingElapsed
            nextSplitDistance += distanceUnitMetres()
        }
    }

    private fun checkPaceTarget() {
        if (!paceTargetEnabled || distance <= 20.0) return
        val paceSeconds = metrics().paceSeconds
        val status = when (lastPaceStatus) {
            -1 -> when {
                paceSeconds >= paceTargetSeconds + 5 -> 1
                paceSeconds >= paceTargetSeconds - 5 -> 0
                else -> -1
            }
            1 -> when {
                paceSeconds <= paceTargetSeconds - 5 -> -1
                paceSeconds <= paceTargetSeconds + 5 -> 0
                else -> 1
            }
            else -> when {
                paceSeconds < paceTargetSeconds - 10 -> -1
                paceSeconds > paceTargetSeconds + 10 -> 1
                else -> 0
            }
        }
        if (status != 0 && status != lastPaceStatus) {
            val difference = kotlin.math.abs(paceSeconds - paceTargetSeconds).toInt()
            val direction = if (status < 0) "faster" else "slower"
            val message = "$difference seconds $direction."
            audioManager.requestAudioFocus(audioFocusRequest)
            tts?.speak(message, TextToSpeech.QUEUE_ADD, null, "pace_warning")
        }
        lastPaceStatus = status
    }

    private fun speakStatus(message: String, utteranceId: String = "pacer_status") {
        if (!ttsReady) {
            pendingStatusMessages.add(message to utteranceId)
            return
        }
        audioManager.requestAudioFocus(audioFocusRequest)
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    private fun speakUpdate() {
        if (!ttsReady) return
        val runMetrics = metrics()
        val seconds = runMetrics.elapsedMillis / 1000
        val measuredDistance = runMetrics.distanceUnits
        val pace = runMetrics.paceSeconds / 60.0
        val parts = mutableListOf<String>()
        val announcements = mapOf(
            "time" to if (announceTime) "Time: " + (seconds / 60) + " minutes " + (seconds % 60) + " seconds" else null,
            "split" to pendingSplitAnnouncements.takeIf { it.isNotEmpty() }?.joinToString(". "),
            "distance" to if (announceDistance) "Distance: " + "%.2f".format(Locale.US, measuredDistance) + if (distanceMiles) " miles" else " kilometres" else null,
            "pace" to if (announcePace) {
                if (pace > 0) "Average pace: " + pace.toInt() + " minutes " +
                    ((pace * 60).toInt() % 60) + if (distanceMiles) " seconds per mile" else " seconds per kilometre"
                else "Pace not available yet"
            } else null
        )
        announcementOrder.forEach { key -> announcements[key]?.let { parts.add(it) } }
        if (parts.isNotEmpty()) {
            audioManager.requestAudioFocus(audioFocusRequest)
            tts?.speak(parts.joinToString(". ") + ".",
                TextToSpeech.QUEUE_FLUSH, null, "pacer_update")
            pendingSplitAnnouncements.clear()
        }
    }

    private fun distanceUnitMetres() = if (distanceMiles) 1609.344 else 1000.0

    private fun abandonAudioFocus() {
        audioManager.abandonAudioFocusRequest(audioFocusRequest)
    }

    private fun updateDisplay() {
        val runMetrics = metrics()
        val seconds = runMetrics.elapsedMillis / 1000
        val measuredDistance = runMetrics.distanceUnits
        val paceSeconds = runMetrics.paceSeconds.toInt()
        val paceUnit = if (distanceMiles) "mile" else "km"
        val paceText = if (runMetrics.paceSeconds > 0) "%02d:%02d /%s".format(paceSeconds / 60, paceSeconds % 60, paceUnit) else "--:-- /$paceUnit"
        val timeText = "%02d:%02d".format(seconds / 60, seconds % 60)
        val totalSeconds = elapsedTotal() / 1000
        val elapsedText = "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)
        val pausedSeconds = ((elapsedTotal() - elapsed()) / 1000).coerceAtLeast(0)
        val pausedText = "%02d:%02d".format(pausedSeconds / 60, pausedSeconds % 60)
        val distanceText = "%.2f %s".format(Locale.US, measuredDistance, if (distanceMiles) "miles" else "km")
        val update = DisplayUpdate(timeText, elapsedText, pausedText, distanceText, paceText, splitHistory.toList())
        if (update != lastUpdateBroadcast) {
            sendBroadcast(Intent(ACTION_UPDATE).setPackage(packageName)
                .putExtra("time", timeText).putExtra("elapsedTime", elapsedText)
                .putExtra("pausedTime", pausedText)
                .putExtra("distance", distanceText).putExtra("pace", paceText)
                .putStringArrayListExtra("splits", ArrayList(splitHistory)))
            lastUpdateBroadcast = update
        }
        val status = if (paused) "Paused" else "$distanceText · Running"
        val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (running || paused) {
            if (status != lastNotificationStatus) {
                notificationManager.notify(NOTIFICATION_ID, notification(status))
                lastNotificationStatus = status
            }
        } else {
            notificationManager.cancel(NOTIFICATION_ID)
            lastNotificationStatus = null
        }
    }

    private fun saveState() {
        getSharedPreferences("pacer", MODE_PRIVATE).edit()
            .putBoolean("running", running || paused).putBoolean("paused", paused).apply()
    }

    private fun announceState() {
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName)
            .putExtra("running", running || paused).putExtra("paused", paused))
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Run", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun notification(text: String): Notification {
        val stopIntent = Intent(this, RunService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(this, 1, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Pacer")
            .setContentText(text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stopPending).build())
            .build()
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated in Android")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        sessionActive = false
        finishRun()
        handler.removeCallbacks(ticker)
        locationManager.removeUpdates(this)
        tts?.stop()
        abandonAudioFocus()
        tts?.shutdown()
        super.onDestroy()
    }
}
