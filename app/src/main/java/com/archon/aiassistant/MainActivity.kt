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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.io.File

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
    val runtimePrefs = remember { context.getSharedPreferences("archon_runtime", 0) }
    var status by remember { mutableStateOf(runtimePrefs.getString("assistant_status", "Your assistant, your rules.") ?: "Your assistant, your rules.") }
    var accessKey by remember { mutableStateOf(SecureKeyStore(context).readPicovoiceKey().orEmpty()) }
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
                    Text("Say your chosen phrase three times in a quiet place.", color = Color(0xFF9AA8C1), fontSize = 13.sp)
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
                    Button(
                        onClick = {
                            if (phrase.isBlank()) { status = "Enter your wake phrase first"; return@Button }
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                permission.launch(Manifest.permission.RECORD_AUDIO); return@Button
                            }
                            try {
                                if (!recording) {
                                    val file = File(context.filesDir, "voice_sample_${sampleCount + 1}.m4a")
                                    val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
                                    r.setAudioSource(MediaRecorder.AudioSource.MIC)
                                    r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                                    r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                                    r.setOutputFile(file.absolutePath)
                                    r.prepare(); r.start(); recorder = r; recording = true
                                    status = "Say: $phrase"
                                } else {
                                    recorder?.stop(); recorder?.release(); recorder = null; recording = false
                                    sampleCount = (sampleCount + 1).coerceAtMost(3)
                                    prefs.edit().putInt("samples", sampleCount).putString("wake_phrase", phrase.trim()).apply()
                                    status = if (sampleCount == 3) "Three samples saved. Voice wake detection still needs device testing." else "Sample saved. Record the phrase again."
                                }
                            } catch (e: Exception) { recording = false; recorder?.release(); recorder = null; status = "Recording failed. Please try again." }
                        },
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = if (recording) Color(0xFFB64B63) else Cyan, contentColor = Ink),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Icon(Icons.Default.Mic, null); Spacer(Modifier.width(8.dp))
                        Text(if (recording) "STOP & SAVE SAMPLE" else "RECORD SAMPLE ${sampleCount + 1}", fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(status, color = Color(0xFF9AA8C1), fontSize = 12.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.weight(1f))
                    Text("Three samples are saved as enrollment recordings. They do not yet verify the speaker; the custom wake phrase uses its own model.", color = Color(0xFF68758D), fontSize = 10.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 18.dp))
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
                                "Custom wake-word detection needs a Picovoice AccessKey. Create a free developer account at console.picovoice.ai.",
                                color = Color(0xFF9AA8C1),
                                fontSize = 12.sp,
                                modifier = Modifier.padding(top = 10.dp, bottom = 8.dp)
                            )
                            OutlinedTextField(
                                value = accessKey,
                                onValueChange = { accessKey = it },
                                label = { Text("Picovoice AccessKey") },
                                placeholder = { Text("Paste your AccessKey") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    try {
                                        if (accessKey.isBlank()) {
                                            SecureKeyStore(context).clearPicovoiceKey()
                                            status = "AccessKey removed"
                                        } else {
                                            SecureKeyStore(context).savePicovoiceKey(accessKey.trim())
                                            status = "AccessKey saved securely. Start ARCHON."
                                        }
                                    } catch (_: Exception) {
                                        status = "Could not securely save the AccessKey"
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                            ) { Text("SAVE ACCESSKEY") }
                            Text("The key is encrypted on this device. Wake phrase model creation needs internet once; detection then runs on-device.", color = Color(0xFF9AA8C1), fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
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
