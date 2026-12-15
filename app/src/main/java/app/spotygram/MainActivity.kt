package app.spotygram

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val app
        get() = (application as AndroidApplication).model

    private val playerConnection by lazy { PlayerConnection(this, app) }
    private var unlocked = false
    private var unlockInProgress = false
    private var pendingShare: Uri? = null
    private var uiUnlocked by mutableStateOf(false)
    private var lockMessage by mutableStateOf(R.string.app_lock_title)
    private val unlockLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            unlockInProgress = false
            if (result.resultCode == Activity.RESULT_OK) {
                unlocked = true
                uiUnlocked = true
                lockMessage = 0
                startUnlockedWork()
                processPendingShare()
            } else {
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val lockEnabled = app.prefs.getBoolean("app_lock", false)
        uiUnlocked = !lockEnabled
        lockMessage = if (lockEnabled) R.string.app_lock_title else 0
        if (savedInstanceState == null) {
            receiveShared(intent)
        } else {
            pendingShare =
                savedInstanceState.getString(KEY_PENDING_SHARE)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        }
        setContent {
            val mode by app.theme.collectAsStateWithLifecycle()
            val dark = resolvedTheme(mode, isSystemInDarkTheme()) != "light"
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            if (!uiUnlocked) {
                SpotygramTheme(mode) {
                    LockedScreen(lockMessage, onOpenSecurity = ::openSecuritySettings)
                }
                return@setContent
            }
            val controller by playerConnection.controller.collectAsStateWithLifecycle()
            val waitingForPlayer by playerConnection.waiting.collectAsStateWithLifecycle()
            val sensitiveClipboard =
                remember {
                    SensitiveClipboardManager(
                        this@MainActivity,
                        isSensitive = { value ->
                            // Only the 43-character CloudSync recovery code leaves key
                            // material on the clipboard; ordinary copies stay normal.
                            value.length == RECOVERY_CODE_CHARS &&
                                runCatching { app.cloudSync.recoveryCode() == value }
                                    .getOrDefault(false)
                        },
                    )
                }
            val picker =
                rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenMultipleDocuments()
                ) { uris ->
                    app.action {
                        uris.forEach { app.importAudio(it) }
                        app.localMode()
                    }
                }
            val permission =
                rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
            LaunchedEffect(Unit) {
                // Metadata progress/completion lives in a notification. Ask once; a denial
                // still lets the job run and the preview remain available in the app.
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED &&
                    !app.prefs.getBoolean("metadata_notification_prompted", false)
                ) {
                    app.prefs.edit().putBoolean("metadata_notification_prompted", true).apply()
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            var coverTarget by remember { mutableStateOf<((ByteArray?) -> Unit)?>(null) }
            val coverPicker =
                rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                    val target = coverTarget
                    coverTarget = null
                    target?.invoke(
                        uri?.let {
                            runCatching {
                                contentResolver.openInputStream(it)?.use { stream ->
                                    stream.readBytes()
                                }
                            }.getOrNull()
                        }
                    )
                }
            val configuration = androidx.compose.ui.platform.LocalConfiguration.current
            val reduceMotion =
                remember(configuration) {
                    runCatching {
                            Settings.Global.getFloat(
                                contentResolver,
                                Settings.Global.ANIMATOR_DURATION_SCALE,
                                1f,
                            )
                        }
                        .getOrDefault(1f) <= 0f
                }
            CompositionLocalProvider(
                LocalApp provides app,
                LocalClipboardManager provides sensitiveClipboard,
                LocalConfiguration provides ViewConfiguration(configuration.screenWidthDp,
                    configuration.screenHeightDp, configuration.fontScale,
                    listOf(configuration.locales[0]), reduceMotion),
            ) { SpotygramTheme(mode) {
                SpotygramUI(
                    app,
                    controller,
                    playerConnecting = waitingForPlayer,
                    onStartPlayback = { tracks, index, order, sourcePlaylistId, mixOverride ->
                        playerConnection.play(
                            tracks,
                            index,
                            order,
                            sourcePlaylistId = sourcePlaylistId,
                            mixOverride = mixOverride,
                        )
                    },
                    onStartPlaybackTransient = { tracks, index, order, sourcePlaylistId, mixOverride ->
                        playerConnection.play(
                            tracks,
                            index,
                            order,
                            persistMode = false,
                            sourcePlaylistId = sourcePlaylistId,
                            mixOverride = mixOverride,
                        )
                    },
                    onStartMoodPlayback = { tracks, index ->
                        playerConnection.playWithMoodContinuation(tracks, index)
                    },
                    onImport = { picker.launch(arrayOf("audio/*")) },
                    onPickCover = { callback ->
                        coverTarget = callback
                        coverPicker.launch("image/*")
                    },
                    onDownload = { ids ->
                        if (
                            Build.VERSION.SDK_INT >= 33 && ids.any { app.track(it)?.local == false }
                        )
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        app.action { app.download(ids) }
                    },
                )
            } }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!refreshLock()) return
        startUnlockedWork()
        processPendingShare()
    }

    override fun onStop() {
        unlocked = false
        uiUnlocked = !app.prefs.getBoolean("app_lock", false)
        if (!uiUnlocked) lockMessage = R.string.app_lock_title
        app.headerSticker.visibility(false)
        app.playback?.cancelPendingStart()
        app.playback?.savePosition()
        playerConnection.stop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (uiUnlocked) (app.updates.installer as UpdateInstaller).resume(this)
    }

    override fun onPause() {
        if (uiUnlocked) (app.updates.installer as UpdateInstaller).pause(this)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingShare?.let { outState.putString(KEY_PENDING_SHARE, it.toString()) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveShared(intent)
    }

    private fun refreshLock(): Boolean {
        if (!app.prefs.getBoolean("app_lock", false)) {
            unlocked = true
            uiUnlocked = true
            lockMessage = 0
            return true
        }
        val manager = getSystemService(KeyguardManager::class.java)
        if (manager?.isDeviceSecure != true) {
            unlocked = false
            uiUnlocked = false
            lockMessage = R.string.app_lock_insecure_device
            return false
        }
        if (!unlocked && !unlockInProgress) {
            val prompt =
                manager.createConfirmDeviceCredentialIntent(
                    tr(R.string.app_lock_title),
                    tr(R.string.app_lock_prompt),
                )
            if (prompt == null) {
                uiUnlocked = false
                lockMessage = R.string.app_lock_unavailable
                return false
            }
            unlockInProgress = true
            unlockLauncher.launch(prompt)
        }
        uiUnlocked = unlocked
        if (!unlocked) lockMessage = R.string.app_lock_title
        return unlocked
    }

    private fun startUnlockedWork() {
        app.headerSticker.visibility(true)
        playerConnection.start()
        // Automatic checks happen only when the app is opened, never in the background.
        app.updates.check()
    }

    private fun receiveShared(intent: Intent?) {
        if (intent?.action == "app.spotygram.SHOW_UPDATES") app.updates.showSettings.value = true
        if (intent?.action == Intent.ACTION_SEND) {
            val uri = validatedSharedAudio(intent)
            if (uri == null) {
                Toast.makeText(this, R.string.share_audio_rejected, Toast.LENGTH_SHORT).show()
                return
            }
            pendingShare = uri
            if (uiUnlocked) processPendingShare()
        }
    }

    private fun validatedSharedAudio(intent: Intent): Uri? {
        if ((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) return null
        val candidates = buildList<Pair<Uri, String?>> {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { add(it to null) }
            // Some senders provide only ClipData. Fall back to those items, keeping the
            // same content://, grant and audio MIME checks applied to EXTRA_STREAM.
            intent.clipData?.let { clip ->
                val description = clip.description
                val clipMime =
                    if (description.mimeTypeCount > 0) description.getMimeType(0) else null
                for (index in 0 until clip.itemCount) {
                    val item = clip.getItemAt(index)
                    item.uri?.let { add(it to clipMime) }
                }
            }
        }
        return candidates.firstOrNull { (uri, itemMime) ->
            uri.scheme?.lowercase() == "content" && sharedAudioMime(uri, itemMime, intent)
        }?.first
    }

    private fun sharedAudioMime(uri: Uri, itemMime: String?, intent: Intent): Boolean {
        val mime =
            (runCatching { contentResolver.getType(uri) }.getOrNull()
                ?: itemMime
                ?: intent.type)?.lowercase()
        return mime != null && mime.startsWith("audio/")
    }

    private fun processPendingShare() {
        val uri = pendingShare ?: return
        pendingShare = null
        app.localMode()
        app.action { app.importAudio(uri) }
    }

    private fun openSecuritySettings() {
        runCatching { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
            .onFailure {
                Toast.makeText(this, R.string.app_lock_unavailable, Toast.LENGTH_SHORT).show()
            }
    }

    companion object {
        private const val KEY_PENDING_SHARE = "pending_share"
        private const val RECOVERY_CODE_CHARS = 43
    }
}

@Composable
private fun LockedScreen(message: Int, onOpenSecurity: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (message != 0) {
                Text(tr(message), textAlign = TextAlign.Center)
            }
            if (
                message == R.string.app_lock_insecure_device ||
                    message == R.string.app_lock_unavailable
            ) {
                Spacer(Modifier.height(16.dp))
                Button(onClick = onOpenSecurity) {
                    Text(tr(R.string.app_lock_open_security))
                }
            }
        }
    }
}
