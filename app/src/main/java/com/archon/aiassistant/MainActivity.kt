package com.archon.aiassistant

import android.Manifest
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val Ink = Color(0xFF080B16)
private val Panel = Color(0xFF121A2B)
private val Cyan = Color(0xFF65E5F4)
private val Violet = Color(0xFF8A7CFF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ArchonApp() }
    }
}

private fun startArchonMicrophone(context: android.content.Context) {
    val intent = Intent(context, AssistantService::class.java)
    ContextCompat.startForegroundService(context, intent)
}

@Composable
private fun ArchonApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("archon_profile", 0) }
    var phrase by remember { mutableStateOf(prefs.getString("wake_phrase", "") ?: "") }
    var sampleCount by remember { mutableIntStateOf(prefs.getInt("samples", 0)) }
    var configured by remember { mutableStateOf(prefs.getBoolean("configured", false)) }
    var recording by remember { mutableStateOf(false) }
    var enrolling by remember { mutableStateOf(false) }
    val enrollmentSentences = listOf("Where are you?", "Please open YouTube.", "Hello, this is my voice.")
    val scope = rememberCoroutineScope()
    val runtimePrefs = remember { context.getSharedPreferences("archon_runtime", 0) }
    var status by remember { mutableStateOf(runtimePrefs.getString("assistant_status", "Your assistant, your rules.") ?: "Your assistant, your rules.") }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var page by remember { mutableStateOf(false) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: android.content.Context?, intent: Intent?) {
                intent?.getStringExtra(AssistantService.EXTRA_STATUS)?.let { status = it }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(AssistantService.ACTION_STATUS),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose {
            try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            status = "Microphone permission granted"
            if (configured) {
                try {
                    startArchonMicrophone(context)
                    status = "Starting microphone…"
                } catch (_: Exception) {
                    status = "Could not start microphone service"
                }
            }
        } else {
            status = "Microphone permission is required"
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        background = Ink, surface = Panel, primary = Cyan, secondary = Violet,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF111B31), Ink, Color(0xFF090D1B))))) {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Waves, null, tint = Cyan, modifier = Modifier.size(25.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("ARCHON", fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { page = !page }) { Icon(Icons.Default.Settings, "Settings", tint = Color.LightGray) }
                }
                if (!configured) {
                    Spacer(Modifier.height(24.dp))
                    Orb(Modifier.size(132.dp))
                    Spacer(Modifier.height(26.dp))
                    Text("Make it yours.", fontSize = 29.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("Choose the name you want to call your assistant.", color = Color(0xFF9AA8C1), textAlign = TextAlign.Center)
                    Spacer(Modifier.height(26.dp))
                    OutlinedTextField(
                        value = phrase, onValueChange = { phrase = it },
                        label = { Text("Your wake phrase") },
                        placeholder = { Text("e.g. Hey Archon") },
                        singleLine = true, shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Cyan, unfocusedBorderColor = Color(0xFF34415B),
                            focusedLabelColor = Cyan, cursorColor = Cyan
                        )
                    )
                    Spacer(Modifier.height(18.dp))
                    Text("VOICE ENROLLMENT", color = Cyan, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("Speak three short sentences. One tap records all samples in sequence.", color = Color(0xFF9AA8C1), fontSize = 13.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        repeat(3) { index ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    Modifier.size(54.dp).clip(CircleShape)
                                        .background(if (sampleCount > index) Cyan.copy(alpha = .18f) else Panel)
                                        .border(1.dp, if (sampleCount > index) Cyan else Color(0xFF34415B), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(if (sampleCount > index) "✓" else "${index + 1}", color = if (sampleCount > index) Cyan else Color.White, fontSize = 19.sp)
                                }
                                Text("Sample ${index + 1}", color = Color(0xFF8D9AB2), fontSize = 11.sp, modifier = Modifier.padding(top = 7.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Text("Read each sentence aloud. ARCHON records all three automatically.", color = Color(0xFF9AA8C1), fontSize = 12.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (enrolling) "SAY THIS NOW" else "NEXT SENTENCE", color = Cyan, fontSize = 10.sp, letterSpacing = 1.5.sp)
                            Text(if (sampleCount < 3) enrollmentSentences[sampleCount] else "Voice samples complete", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                            if (enrolling) Text("Recording for 5 seconds…", color = Color(0xFF9AA8C1), fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = {
                            if (phrase.isBlank()) { status = "Enter your wake phrase first"; return@Button }
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { permission.launch(Manifest.permission.RECORD_AUDIO); return@Button }
                            if (!enrolling && sampleCount < 3) {
                                enrolling = true
                                scope.launch {
                                    try {
                                        while (sampleCount < 3) {
                                            val current = sampleCount
                                            val file = File(context.filesDir, "voice_sample_" + (current + 1) + ".m4a")
                                            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
                                            recorder = r
                                            r.setAudioSource(MediaRecorder.AudioSource.MIC)
                                            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                                            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                                            r.setOutputFile(file.absolutePath)
                                            r.prepare()
                                            r.start()
                                            recording = true
                                            status = "Recording sample " + (current + 1) + " of 3. Say: " + enrollmentSentences[current]
                                            delay(5000)
                                            try { r.stop() } finally { r.release() }
                                            recorder = null
                                            recording = false
                                            sampleCount = current + 1
                                            prefs.edit().putInt("samples", sampleCount).putString("wake_phrase", phrase.trim()).apply()
                                            status = if (sampleCount < 3) "Sample saved. Next sentence coming…" else "All 3 voice samples saved."
                                            if (sampleCount < 3) delay(700)
                                        }
                                    } catch (e: Exception) {
                                        try { recorder?.release() } catch (_: Exception) {}
                                        recorder = null
                                        recording = false
                                        status = "Recording interrupted. Tap to continue from sample " + (sampleCount + 1) + "."
                                    } finally { enrolling = false }
                                }
                            }
                        },
                        enabled = !enrolling && sampleCount < 3,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Ink),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Icon(Icons.Default.Mic, null); Spacer(Modifier.width(8.dp))
                        Text(if (enrolling) "RECORDING…" else if (sampleCount == 3) "SAMPLES COMPLETE" else "START VOICE ENROLLMENT", fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(status, color = Color(0xFF9AA8C1), fontSize = 12.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.weight(1f))
                    Text("These are saved voice recordings for enrollment. They do not yet provide biometric owner verification.", color = Color(0xFF68758D), fontSize = 10.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 18.dp))
                } else {
                    Spacer(Modifier.height(55.dp))
                    Orb(Modifier.size(190.dp))
                    Spacer(Modifier.height(38.dp))
                    Text("I'm listening.", fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text("Say “$phrase” to get my attention", color = Color(0xFF9AA8C1), fontSize = 14.sp)
                    Spacer(Modifier.height(36.dp))
                    Surface(color = Panel, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp)) {
                            Text("ASSISTANT STATUS", color = Cyan, fontSize = 11.sp, letterSpacing = 2.sp)
                            Text(status, modifier = Modifier.padding(top = 10.dp), color = Color.White)
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Button(onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            permission.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            try {
                                startArchonMicrophone(context)
                                status = "Starting microphone…"
                            } catch (_: Exception) {
                                status = "Could not start microphone service"
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(18.dp)) {
                        Icon(Icons.Default.Mic, null); Spacer(Modifier.width(8.dp)); Text("START ASSISTANT")
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = {
                        configured = false
                        prefs.edit().putBoolean("configured", false).apply()
                    }, modifier = Modifier.fillMaxWidth()) { Text("Edit voice setup") }
                    Spacer(Modifier.weight(1f))
                    Text("The wake-word engine listens locally in the foreground service. Command speech recognition starts only after your wake phrase.", color = Color(0xFF68758D), fontSize = 10.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 18.dp))
                }
                if (page) {
                    Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Text("ARCHON SETTINGS", color = Cyan, fontWeight = FontWeight.Bold)
                            Text("Wake phrase: ${phrase.ifBlank { "Not set" }}", modifier = Modifier.padding(top = 8.dp))
                            Text("Voice samples: $sampleCount / 3", color = Color(0xFF9AA8C1))
                            Text(
                                "Offline wake-word detection is built into ARCHON. No AccessKey or developer account is required.",
                                color = Color(0xFF9AA8C1),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(top = 10.dp)
                            )
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(sampleCount, phrase) {
        if (sampleCount == 3 && phrase.isNotBlank()) {
            prefs.edit().putBoolean("configured", true).putString("wake_phrase", phrase.trim()).apply()
            configured = true
        }
    }
}

@Composable
private fun Orb(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "orb")
    val pulse by transition.animateFloat(initialValue = .92f, targetValue = 1.06f, animationSpec = infiniteRepeatable(tween(1700), RepeatMode.Reverse), label = "pulse")
    Box(modifier.scale(pulse).clip(CircleShape).background(Brush.radialGradient(listOf(Color(0xFF9AF6FF), Color(0xFF4A9EEB), Color(0xFF6554C8), Color.Transparent))).border(1.dp, Cyan.copy(alpha = .65f), CircleShape), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize(.58f).clip(CircleShape).background(Brush.radialGradient(listOf(Color.White, Cyan, Violet))))
    }
}
