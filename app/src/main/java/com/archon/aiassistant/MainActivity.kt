package com.archon.aiassistant

import android.Manifest
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Build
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    val hasOwnerProfile = remember { OwnerVoiceProfile.isReady(context) }
    var sampleCount by remember { mutableIntStateOf(if (hasOwnerProfile) prefs.getInt("samples", 0) else 0) }
    var configured by remember { mutableStateOf(prefs.getBoolean("configured", false) && hasOwnerProfile) }
    var enrolling by remember { mutableStateOf(false) }
    val enrollmentSentences = listOf("Where are you right now? Please tell me your location.", "Please open YouTube and play my favorite video.", "Hello, this is my voice and I am using ARCHON.")
    val scope = rememberCoroutineScope()
    val runtimePrefs = remember { context.getSharedPreferences("archon_runtime", 0) }
    var status by remember { mutableStateOf(runtimePrefs.getString("assistant_status", "Your assistant, your rules.") ?: "Your assistant, your rules.") }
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

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && configured) {
            try {
                startArchonMicrophone(context)
                status = "Starting ARCHON background assistant…"
            } catch (_: Exception) {
                status = "Could not start microphone service"
            }
        } else if (!granted) {
            status = "Allow notifications so ARCHON can show its required background status."
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            status = "Microphone permission granted"
            if (configured) {
                if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    try {
                        startArchonMicrophone(context)
                        status = "Starting ARCHON background assistant…"
                    } catch (_: Exception) {
                        status = "Could not start microphone service"
                    }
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
                            if (enrolling) Text("Recording and analyzing your voice…", color = Color(0xFF9AA8C1), fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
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
                                        if (sampleCount == 0) OwnerVoiceProfile.clearEnrollment(context)
                                        while (sampleCount < 3) {
                                            val current = sampleCount
                                            status = "Recording sample " + (current + 1) + " of 3. Say: " + enrollmentSentences[current]
                                            val pcm = withContext(Dispatchers.IO) {
                                                OwnerVoiceProfile.capturePcm(context, 5000)
                                            }
                                            val embedding = withContext(Dispatchers.Default) {
                                                OwnerVoiceProfile.createEmbedding(context, pcm)
                                            }
                                            OwnerVoiceProfile.saveEnrollmentEmbedding(context, current, embedding)
                                            sampleCount = current + 1
                                            prefs.edit().putInt("samples", sampleCount).putString("wake_phrase", phrase.trim()).apply()
                                            status = if (sampleCount < 3) "Voice sample analyzed. Next sentence coming…" else "Building your owner voice profile…"
                                            if (sampleCount < 3) kotlinx.coroutines.delay(700)
                                        }
                                        withContext(Dispatchers.Default) {
                                            OwnerVoiceProfile.finalizeEnrollment(context)
                                        }
                                        prefs.edit().putBoolean("configured", true).putString("wake_phrase", phrase.trim()).apply()
                                        configured = true
                                        status = "Owner voice profile created. ARCHON recognizes your enrolled voice."
                                    } catch (e: Exception) {
                                        status = "Voice enrollment failed: " + (e.message ?: "Please try again")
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
                    Text("Three samples create an on-device voice profile. Voice matching is not a replacement for phone biometrics.", color = Color(0xFF68758D), fontSize = 10.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 18.dp))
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
                        } else if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            try {
                                startArchonMicrophone(context)
                                status = "Starting ARCHON background assistant…"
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
                        sampleCount = 0
                        OwnerVoiceProfile.clearEnrollment(context)
                        prefs.edit().putBoolean("configured", false).putInt("samples", 0).apply()
                    }, modifier = Modifier.fillMaxWidth()) { Text("Edit voice setup") }
                    Spacer(Modifier.weight(1f))
                    Text("After the wake phrase, ARCHON checks your voice locally before accepting a command.", color = Color(0xFF68758D), fontSize = 10.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 18.dp))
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
    LaunchedEffect(Unit) {
        if (!hasOwnerProfile) {
            OwnerVoiceProfile.clearEnrollment(context)
            prefs.edit().putBoolean("configured", false).putInt("samples", 0).apply()
        }
    }
    LaunchedEffect(sampleCount, phrase) {
        if (sampleCount == 3 && phrase.isNotBlank() && OwnerVoiceProfile.isReady(context)) {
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
