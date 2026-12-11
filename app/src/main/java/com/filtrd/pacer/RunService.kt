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
import kotlin.math.roundToInt

class RunService : Service(), LocationListener {
    private data class RunMetrics(
        val elapsedMillis: Long,
        val distanceUnits: Double,
        val paceSeconds: Double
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
        const val ACTION_STATE = "com.filtrd.pacer.STATE"
        private const val CHANNEL_ID = "pacer_run"
        private const val NOTIFICATION_ID = 1
        private const val LOCATION_UPDATE_INTERVAL_MS = 2_000L
        private const val MAX_LOCATION_ACCURACY_METRES = 30f
        private const val MAX_DISTANCE_SEGMENT_METRES = 100f
        private const val AUTO_PAUSE_SPEED_METRES_PER_SECOND = 0.8f
        private const val AUTO_RESUME_SPEED_METRES_PER_SECOND = 1.2f
        private const val AUTO_PAUSE_DELAY_MS = 5_000L
        private const val MIN_DISTANCE_FOR_PACE_METRES = 20.0
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var locationManager: LocationManager
    private var tts: TextToSpeech? = null
    private lateinit var audioManager: AudioManager
    private lateinit var audioFocusRequest: AudioFocusRequest
    private var ttsReady = false
    private var audioFocusHeld = false
    private val pendingStatusMessages = mutableListOf<Pair<String, String>>()
    private var sessionActive = false
    private var stopAfterEndAnnouncement = false
    private var running = false
    private var paused = false
    private var startTime = 0L
    private var elapsedBeforePause = 0L
    private var distance = 0.0
    private var lastLocation: Location? = null
    private var paceWarningInterval = 0L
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
    private var currentSpeedMetresPerSecond = 0f
    private var pendingPaceWarning: String? = null
    private var nextPaceWarning = 0L
    private var paceWarningStartElapsed = 0L
    private var paceWarningStartDistance = 0.0
    private var nextDistance = 0.0
    private var nextSplitDistance = 0.0
    private var lastSplitElapsed = 0L
    private val pendingSplitAnnouncements = mutableListOf<String>()
    private var lastLocationElapsed = 0L
    private var lastNotificationStatus: String? = null

    private val ticker = object : Runnable {
        override fun run() {
            if (!running && !paused) return
            if (running) checkAnnouncements()
            updateNotification()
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
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        abandonAudioFocus()
                    }
                })
                pendingStatusMessages.toList().forEachIndexed { index, (message, utteranceId) ->
                    requestAudioFocus()
                    tts?.speak(message, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, utteranceId)
                }
                pendingStatusMessages.clear()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                paceWarningInterval = intent.getLongExtra("paceWarningSeconds", 300) * 1000L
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
        nextPaceWarning = paceWarningInterval
        paceWarningStartElapsed = 0L
        paceWarningStartDistance = 0.0
        nextDistance = distanceInterval
        nextSplitDistance = distanceUnitMetres()
        lastSplitElapsed = 0L
        pendingSplitAnnouncements.clear()
        currentSpeedMetresPerSecond = 0f
        pendingPaceWarning = null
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
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, LOCATION_UPDATE_INTERVAL_MS, 0f, this, Looper.getMainLooper())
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
        updateNotification()
    }

    private fun resumeRun() {
        if (!paused) return
        startTime = SystemClock.elapsedRealtime()
        running = true
        paused = false
        lastLocation = null
        lastLocationElapsed = elapsedBeforePause
        currentSpeedMetresPerSecond = 0f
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
        updateNotification()
        if (sessionActive) {
            sessionActive = false
            speakStatus("Run ended.", "pacer_run_ended")
        }
    }

    private fun elapsed() = if (running) elapsedBeforePause + SystemClock.elapsedRealtime() - startTime else elapsedBeforePause

    override fun onLocationChanged(location: Location) {
        if (location.hasAccuracy() && location.accuracy > MAX_LOCATION_ACCURACY_METRES) return
        val previous = lastLocation
        if (previous != null && location.elapsedRealtimeNanos <= previous.elapsedRealtimeNanos) return
        val speed = locationSpeed(location, previous)
        val currentElapsed = elapsed()
        if (updateMovementState(location, speed, currentElapsed) || !running) return
        currentSpeedMetresPerSecond = speed
        trackDistance(location, previous, currentElapsed)
        checkAnnouncements()
        updateNotification()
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
            if (speed >= AUTO_RESUME_SPEED_METRES_PER_SECOND) resumeAutomatically(location)
            else {
                lastLocation = location
                lastLocationElapsed = currentElapsed
            }
            return true
        }
        if (!running) return true
        if (detectStopping && speed < AUTO_PAUSE_SPEED_METRES_PER_SECOND) {
            if (stationarySince == 0L) stationarySince = SystemClock.elapsedRealtime()
            if (SystemClock.elapsedRealtime() - stationarySince >= AUTO_PAUSE_DELAY_MS) {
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
            if (metres in 0f..MAX_DISTANCE_SEGMENT_METRES) {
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
        updateNotification()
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
        updateNotification()
    }

    private fun checkAnnouncements() {
        val currentElapsed = elapsed()
        val (paceWarningDue, nextPaceWarningValue) =
            advanceTimeInterval(currentElapsed, paceWarningInterval, nextPaceWarning)
        nextPaceWarning = nextPaceWarningValue
        if (paceWarningDue) checkPaceTarget(currentElapsed)

        val (distanceDue, nextDistanceValue) =
            advanceDistanceInterval(distance, distanceInterval, nextDistance)
        nextDistance = nextDistanceValue
        val runUpdatesDue = distanceDue || pendingSplitAnnouncements.isNotEmpty()
        if (runUpdatesDue || (paceWarningDue && pendingPaceWarning != null)) {
            speakUpdate(runUpdatesDue, paceWarningDue)
        }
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
            if (announceSplit) {
                pendingSplitAnnouncements.add("Last $unit: ${splitSeconds / 60} minutes ${splitSeconds % 60} seconds")
            }
            lastSplitElapsed = crossingElapsed
            nextSplitDistance += distanceUnitMetres()
        }
    }

    private fun checkPaceTarget(currentElapsed: Long) {
        pendingPaceWarning = null
        val intervalElapsed = currentElapsed - paceWarningStartElapsed
        val intervalDistance = distance - paceWarningStartDistance
        paceWarningStartElapsed = currentElapsed
        paceWarningStartDistance = distance

        if (!paceTargetEnabled || intervalElapsed <= 0L ||
            intervalDistance <= MIN_DISTANCE_FOR_PACE_METRES) return

        val paceSeconds = intervalElapsed / 1000.0 / (intervalDistance / distanceUnitMetres())
        val difference = kotlin.math.abs(paceSeconds - paceTargetSeconds).roundToInt()
        pendingPaceWarning = when {
            difference == 0 -> "On target."
            paceSeconds < paceTargetSeconds -> "${formatPaceDifference(difference)} faster."
            else -> "${formatPaceDifference(difference)} slower."
        }
    }

    private fun formatPaceDifference(seconds: Int): String {
        if (seconds < 60) return "$seconds seconds"
        val minutes = seconds / 60
        val remainingSeconds = seconds % 60
        return if (remainingSeconds == 0) {
            "$minutes ${if (minutes == 1) "minute" else "minutes"}"
        } else {
            "$minutes ${if (minutes == 1) "minute" else "minutes"} $remainingSeconds seconds"
        }
    }

    private fun speakStatus(message: String, utteranceId: String = "pacer_status") {
        if (!ttsReady) {
            pendingStatusMessages.add(message to utteranceId)
            return
        }
        requestAudioFocus()
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    private fun speakUpdate(includeRunUpdates: Boolean, includePaceWarning: Boolean) {
        if (!ttsReady) return
        val parts = mutableListOf<String>()
        if (includeRunUpdates) {
            val runMetrics = metrics()
            val seconds = runMetrics.elapsedMillis / 1000
            val measuredDistance = runMetrics.distanceUnits
            val pace = runMetrics.paceSeconds / 60.0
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
        }
        if (includePaceWarning) {
            pendingPaceWarning?.let { parts.add("Pace warning: $it") }
        }
        if (parts.isNotEmpty()) {
            requestAudioFocus()
            tts?.speak(parts.joinToString(". ") + ".",
                TextToSpeech.QUEUE_FLUSH, null, "pacer_update")
            if (includeRunUpdates) pendingSplitAnnouncements.clear()
            if (includePaceWarning) pendingPaceWarning = null
        }
    }

    private fun distanceUnitMetres() = if (distanceMiles) 1609.344 else 1000.0

    private fun requestAudioFocus() {
        if (audioFocusHeld) return
        audioFocusHeld = audioManager.requestAudioFocus(audioFocusRequest) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        if (!audioFocusHeld) return
        audioManager.abandonAudioFocusRequest(audioFocusRequest)
        audioFocusHeld = false
    }

    private fun updateNotification() {
        val status = if (paused) {
            "Paused"
        } else {
            val measuredDistance = metrics().distanceUnits
            val distanceText = "%.2f %s".format(
                Locale.US,
                measuredDistance,
                if (distanceMiles) "miles" else "km"
            )
            "$distanceText · Running"
        }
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
