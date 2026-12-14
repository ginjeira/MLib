package app.spotygram

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AndroidAutomationRuntime(context: Context, private val app: SpotygramApp) {
    private val appContext: Context = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())

    private var started = false
    private var closed = false

    private val externalDeviceIds = HashSet<Int>()
    private val pendingHeadsetDeviceIds = HashSet<Int>()
    private var headsetDebounce: Runnable? = null
    private var audioCallbackRegistered = false

    private var currentNetwork: Network? = null
    private var hasNetwork = false
    private var isWifi = false
    private var networkCallbackRegistered = false

    private var batteryLow = false
    private var batteryReceiverRegistered = false

    private var previousTimeWindowIds: Set<String> = emptySet()
    private var timeWindowsSeeded = false
    private var lastTimeTickMinuteBucket: Long? = null
    private var timeTickerJob: Job? = null

    private val audioManager: AudioManager?
        get() = runCatching { appContext.getSystemService(AudioManager::class.java) }.getOrNull()

    private val connectivityManager: ConnectivityManager?
        get() =
            runCatching { appContext.getSystemService(ConnectivityManager::class.java) }.getOrNull()

    private val audioDeviceCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                safe { refreshExternalAudioDevices() }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                safe { refreshExternalAudioDevices() }
            }
        }

    private val networkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val capabilities =
                    runCatching { connectivityManager?.getNetworkCapabilities(network) }
                        .getOrNull()
                val wifi =
                    capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                mainHandler.post {
                    if (closed) return@post
                    currentNetwork = network
                    updateNetworkState(hasNetwork = true, isWifi = wifi)
                }
            }

            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) {
                val wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                mainHandler.post {
                    if (closed) return@post
                    val active = activeNetworkOrNull()
                    if (network != currentNetwork && network != active) return@post
                    currentNetwork = network
                    updateNetworkState(hasNetwork = true, isWifi = wifi)
                }
            }

            override fun onLost(network: Network) {
                mainHandler.post {
                    if (closed) return@post
                    if (currentNetwork != null && network != currentNetwork) {
                        return@post
                    }
                    val active = activeNetworkOrNull()
                    if (active != null && active != network) {
                        currentNetwork = active
                        val capabilities =
                            runCatching {
                                    connectivityManager?.getNetworkCapabilities(active)
                                }
                                .getOrNull()
                        val wifi =
                            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ==
                                true
                        updateNetworkState(hasNetwork = true, isWifi = wifi)
                        return@post
                    }
                    currentNetwork = null
                    updateNetworkState(hasNetwork = false, isWifi = false)
                }
            }
        }

    private val batteryReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_BATTERY_LOW -> updateBatteryLow(true)
                    Intent.ACTION_BATTERY_OKAY -> updateBatteryLow(false)
                }
            }
        }

    init {
        start()
    }

    fun start() {
        if (started || closed) return
        started = true
        safe { seedExternalAudioDevices() }
        safe { registerAudioDeviceCallback() }
        safe {
            seedNetworkState()
            registerNetworkCallback()
        }
        safe {
            seedBatteryState()
            registerBatteryReceiver()
        }
        safe { startTimeTicker() }
    }

    fun close() {
        if (closed) return
        closed = true
        headsetDebounce?.let { mainHandler.removeCallbacks(it) }
        headsetDebounce = null
        pendingHeadsetDeviceIds.clear()
        mainHandler.removeCallbacksAndMessages(null)
        timeTickerJob?.cancel()
        timeTickerJob = null
        if (audioCallbackRegistered) {
            audioCallbackRegistered = false
            runCatching { audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback) }
        }
        if (networkCallbackRegistered) {
            networkCallbackRegistered = false
            runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        }
        if (batteryReceiverRegistered) {
            batteryReceiverRegistered = false
            runCatching { appContext.unregisterReceiver(batteryReceiver) }
        }
    }

    private fun seedExternalAudioDevices() {
        val manager = audioManager ?: return
        val devices = queryExternalDevices(manager)
        externalDeviceIds.clear()
        externalDeviceIds.addAll(devices)
        pendingHeadsetDeviceIds.clear()
    }

    private fun registerAudioDeviceCallback() {
        val manager = audioManager ?: return
        manager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        audioCallbackRegistered = true
    }

    private fun refreshExternalAudioDevices() {
        if (closed) return
        val manager = audioManager ?: return
        val devices = queryExternalDevices(manager)
        val previous = externalDeviceIds.toSet()
        val added = devices - previous
        externalDeviceIds.clear()
        externalDeviceIds.addAll(devices)
        if (devices.isEmpty()) {
            pendingHeadsetDeviceIds.clear()
            cancelHeadsetDebounce()
            return
        }
        pendingHeadsetDeviceIds.retainAll(devices)
        if (added.isNotEmpty()) {
            pendingHeadsetDeviceIds.addAll(added)
        }
        if (pendingHeadsetDeviceIds.isEmpty()) {
            cancelHeadsetDebounce()
            return
        }
        if (added.isEmpty()) return
        val runnable =
            Runnable {
                headsetDebounce = null
                if (closed) return@Runnable
                val hasPending = pendingHeadsetDeviceIds.any { it in externalDeviceIds }
                pendingHeadsetDeviceIds.clear()
                if (hasPending && externalDeviceIds.isNotEmpty()) {
                    triggerEvent(AutomationTriggerKind.HEADSET_CONNECTED)
                }
            }
        cancelHeadsetDebounce()
        headsetDebounce = runnable
        mainHandler.postDelayed(runnable, HEADSET_DEBOUNCE_MS)
    }

    private fun cancelHeadsetDebounce() {
        headsetDebounce?.let { mainHandler.removeCallbacks(it) }
        headsetDebounce = null
    }

    private fun queryExternalDevices(manager: AudioManager): Set<Int> {
        val devices =
            try {
                manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            } catch (_: Exception) {
                return emptySet()
            }
        val result = HashSet<Int>()
        for (device in devices) {
            if (isExternalAudioDevice(device)) result += device.id
        }
        return result
    }

    private fun isExternalAudioDevice(device: AudioDeviceInfo): Boolean {
        val type = device.type
        return when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_AUX_LINE,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> true
            else ->
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        }
    }

    private fun activeNetworkOrNull(): Network? =
        try {
            connectivityManager?.activeNetwork
        } catch (_: Exception) {
            null
        }

    private fun seedNetworkState() {
        val manager = connectivityManager ?: return
        val network = activeNetworkOrNull()
        currentNetwork = network
        val capabilities =
            try {
                network?.let { manager.getNetworkCapabilities(it) }
            } catch (_: Exception) {
                null
            }
        hasNetwork = network != null && capabilities != null
        isWifi =
            hasNetwork &&
                capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    private fun registerNetworkCallback() {
        val manager = connectivityManager ?: return
        manager.registerDefaultNetworkCallback(networkCallback)
        networkCallbackRegistered = true
    }

    private fun updateNetworkState(hasNetwork: Boolean, isWifi: Boolean) {
        if (closed) return
        val wasHasNetwork = this.hasNetwork
        val wasWifi = this.isWifi
        this.hasNetwork = hasNetwork
        this.isWifi = hasNetwork && isWifi
        if (!wasWifi && this.isWifi) {
            triggerEvent(AutomationTriggerKind.WIFI_CONNECTED)
        }
        if (wasHasNetwork && !this.hasNetwork) {
            triggerEvent(AutomationTriggerKind.NETWORK_LOST)
        }
    }

    private fun seedBatteryState() {
        val manager =
            runCatching { appContext.getSystemService(BatteryManager::class.java) }.getOrNull()
        val capacity =
            runCatching { manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
                .getOrNull() ?: -1
        val charging = runCatching { manager?.isCharging == true }.getOrDefault(false)
        batteryLow = capacity in 0..15 && !charging
    }

    private fun registerBatteryReceiver() {
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_LOW)
                addAction(Intent.ACTION_BATTERY_OKAY)
            }
        ContextCompat.registerReceiver(
            appContext,
            batteryReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        batteryReceiverRegistered = true
    }

    private fun updateBatteryLow(low: Boolean) {
        if (closed) return
        val wasLow = batteryLow
        batteryLow = low
        if (!wasLow && batteryLow) {
            triggerEvent(AutomationTriggerKind.BATTERY_LOW)
        }
    }

    private fun startTimeTicker() {
        if (timeTickerJob != null) return
        timeTickerJob =
            app.scope.launch {
                try {
                    app.awaitLibrary()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                }
                try {
                    app.automations.ensureLoaded()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                }
                if (closed) return@launch
                try {
                    seedTimeWindowState()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                }
                while (isActive) {
                    if (closed) return@launch
                    val bucket = currentMinuteBucket()
                    val lastBucket = lastTimeTickMinuteBucket
                    if (lastBucket == null || bucket > lastBucket) {
                        try {
                            tickTimeWindow()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                        }
                        lastTimeTickMinuteBucket = currentMinuteBucket()
                    }
                    val waitMs =
                        try {
                            millisUntilNextMinute()
                        } catch (_: Exception) {
                            60_000L
                        }
                    delay(waitMs)
                }
            }
    }

    private fun currentMinuteBucket(now: Long = System.currentTimeMillis()): Long =
        Math.floorDiv(now, 60_000L)

    private fun millisUntilNextMinute(): Long {
        val now = System.currentTimeMillis()
        val wait = 60_000L - Math.floorMod(now, 60_000L)
        return wait.coerceAtLeast(MIN_TIME_TICK_DELAY_MS)
    }

    private fun enabledTimeWindowRules(): List<AutomationRule> {
        val rules =
            try {
                app.automations.rules.value
            } catch (_: Exception) {
                return emptyList()
            }
        return rules.filter {
            it.enabled && it.trigger == AutomationTriggerKind.TIME_WINDOW
        }
    }

    private fun currentTimeWindowRuleIds(rules: List<AutomationRule>): Set<String> {
        val now = System.currentTimeMillis()
        val parts = automationTimeParts(now, TimeZone.getDefault())
        val result = LinkedHashSet<String>()
        for (rule in rules) {
            if (
                automationWindowContains(
                    parts.isoDayOfWeek,
                    parts.minuteOfDay,
                    rule.daysMask,
                    rule.startMinute,
                    rule.endMinute,
                )
            ) {
                result += rule.id
            }
        }
        return result
    }

    private fun seedTimeWindowState() {
        val rules = enabledTimeWindowRules()
        previousTimeWindowIds = currentTimeWindowRuleIds(rules)
        timeWindowsSeeded = true
        lastTimeTickMinuteBucket = currentMinuteBucket()
    }

    private fun tickTimeWindow() {
        if (closed) return
        val rules = enabledTimeWindowRules()
        val current = currentTimeWindowRuleIds(rules)
        if (!timeWindowsSeeded) {
            previousTimeWindowIds = current
            timeWindowsSeeded = true
            return
        }
        val previous = previousTimeWindowIds
        previousTimeWindowIds = current
        val newlyEntered = current - previous
        if (newlyEntered.isNotEmpty()) {
            triggerEvent(AutomationTriggerKind.TIME_WINDOW, newlyEntered)
        }
    }

    private fun triggerEvent(kind: AutomationTriggerKind, onlyRuleIds: Set<String>? = null) {
        if (closed) return
        safe { app.automationCoordinator.triggerEvent(kind, onlyRuleIds) }
    }

    private inline fun safe(block: () -> Unit) {
        try {
            block()
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val HEADSET_DEBOUNCE_MS = 400L
        const val MIN_TIME_TICK_DELAY_MS = 1_000L
    }
}
