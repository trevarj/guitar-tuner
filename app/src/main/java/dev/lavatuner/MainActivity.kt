package dev.lavatuner

import android.Manifest
import android.animation.ValueAnimator
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.isActive

class MainActivity : ComponentActivity() {
    private val session by viewModels<Session>()
    private var foreground by mutableStateOf(false)
    private var granted by mutableStateOf(false)
    private var blocked by mutableStateOf(false)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        blocked = !allowed && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
    }

    override fun onResume() {
        super.onResume()
        granted = session.mic.allowed()
        blocked = !granted && session.asked && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        foreground = true
    }

    override fun onPause() {
        foreground = false
        super.onPause()
    }

    private fun request() {
        if (blocked) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } else {
            session.askedPermission()
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val s = session
            val view = LocalView.current
            val live = s.active && foreground && granted
            val animating = foreground && s.active && !s.options.reducedMotion && ValueAnimator.areAnimatorsEnabled()
            DisposableEffect(animating) {
                val previous = window.attributes.preferredRefreshRate
                if (animating) window.attributes = window.attributes.apply { preferredRefreshRate = 60f }
                onDispose {
                    if (animating) window.attributes = window.attributes.apply { preferredRefreshRate = previous }
                }
            }
            LaunchedEffect(foreground, s.active) {
                if (foreground && s.active && !granted && !s.asked) request()
            }
            LaunchedEffect(s.active, granted, s.bass) {
                if (granted && s.active) {
                    // Lifecycle cancellation must release the recorder even when Android
                    // suspends frame delivery before Compose can recompose on pause.
                    repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        s.suspendCapture(Input.Starting)
                        try {
                            s.mic.listen(s.bass) { source, frame ->
                                if (source == Input.Denied) granted = false
                                if (s.process(source, frame)) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            }
                        } finally { s.suspendCapture(Input.Off) }
                    }
                } else s.suspendCapture(if (granted) Input.Off else Input.Denied)
            }
            DisposableEffect(live, s.input) {
                view.keepScreenOn = live && s.input.listening
                onDispose { view.keepScreenOn = false }
            }
            BackHandler(s.page != Page.Dial || s.guide != null) {
                when (s.page) {
                    Page.Dial -> s.leavingGuide { s.auto(); finish() }
                    Page.Panel -> s.page = Page.Dial
                    Page.Settings, Page.Presets -> s.page = Page.Panel
                    Page.Editor -> s.page = Page.Presets
                    Page.Summary -> { s.auto(); s.page = Page.Dial }
                }
            }
            Tuner(s, foreground, granted, blocked, ::request)
        }
    }
}

@Composable
private fun Tuner(s: Session, foreground: Boolean, granted: Boolean, blocked: Boolean, request: () -> Unit) {
    val resources = LocalView.current.resources
    val count = s.options.blobCount
    val size = s.options.blobSize
    val depth = s.options.tankDepth
    val material = s.options.lavaMaterial
    val lava = remember(resources) { Lava(resources, count, size, depth, material) }
    LaunchedEffect(lava, count, size, depth, material) { lava.configure(count, size, depth, material) }
    val reading by rememberUpdatedState(s.lavaReading)
    val still = s.options.reducedMotion || !ValueAnimator.areAnimatorsEnabled()
    val running = foreground && s.active
    LaunchedEffect(running, still, if (running && still) reading else null) {
        if (!running) return@LaunchedEffect
        if (still) lava.update(0f, reading, true)
        else {
            var previous = withFrameNanos { it }
            while (isActive) {
                val now = withFrameNanos { it }
                lava.update((now - previous) / 1e9f, reading, false)
                previous = now
            }
        }
    }
    val accent = s.reading.accent
    val theme = remember(accent) { darkColorScheme(primary = accent, onPrimary = DarkText,
        background = Night, onBackground = Ink, surface = Color(0xff211d28), onSurface = Ink) }
    MaterialTheme(colorScheme = theme) {
        CompositionLocalProvider(LocalLava provides lava, Tint provides accent) {
            Box(Modifier.fillMaxSize()) {
                val shade = remember { Brush.verticalGradient(listOf(Color.Black.copy(.29f), Color.Transparent,
                    Color.Transparent, Color.Transparent, Color.Black.copy(.36f))) }
                Canvas(Modifier.matchParentSize()) {
                    with(lava) { drawChamber() }
                    drawRect(shade)
                }
                Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    if (s.active) {
                        val open = s.page == Page.Panel
                        LiveDial(s, granted, blocked, request, Modifier.weight(if (open) .565f else 1f))
                        if (open) Panel(s, Modifier.weight(.435f))
                        else Handle(s)
                    } else {
                        Spacer(Modifier.weight(.055f))
                        FullSheet(s, Modifier.weight(.945f))
                    }
                }
            }
            if (s.confirm != null) AlertDialog(onDismissRequest = { s.discard(false) },
                title = { Text("End this guide?") }, text = { Text("Your tuned and skipped progress will be discarded.") },
                confirmButton = { TextButton({ s.discard(true) }) { Text("End guide") } },
                dismissButton = { TextButton({ s.discard(false) }) { Text("Keep tuning") } })
        }
    }
}
