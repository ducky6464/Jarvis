package com.jarvis.assistant

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Cyan = Color(0xFF63DFFF)
private val Deep = Color(0xFF050A12)
private val Panel = Color(0xFF0D1926)
private val Muted = Color(0xFF7893A8)
private val Green = Color(0xFF83E8BB)

class JarvisLabActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        JarvisAppVisibility.activityStarted()
    }

    override fun onStop() {
        JarvisAppVisibility.activityStopped()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appVersion = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "Unknown"
        }.getOrDefault("Unknown")
        val appearancePrefs = getSharedPreferences("jarvis_settings", MODE_PRIVATE)
        val accentName = appearancePrefs.getString("accent_color", "Cyan") ?: "Cyan"
        val accentColor = when (accentName) {
            "Emerald" -> Color(0xFF83E8BB)
            "Violet" -> Color(0xFFB69CFF)
            "Amber" -> Color(0xFFFFC36B)
            else -> Cyan
        }
        val backgroundName = appearancePrefs.getString("background_theme", "Midnight") ?: "Midnight"
        val backgroundColor = when (backgroundName) {
            "Ocean" -> Color(0xFF071624)
            "Forest" -> Color(0xFF061710)
            else -> Deep
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = accentColor, background = backgroundColor, surface = backgroundColor.copy(alpha = 0.94f))) {
                JarvisLabScreen(
                    appVersion = appVersion,
                    accentColor = accentColor,
                    backgroundColor = backgroundColor,
                    onOpenChat = { startActivity(Intent(this, MainActivity::class.java)) },
                    onOpenVisualMode = {
                        startActivity(Intent(this, MainActivity::class.java)
                            .putExtra(MainActivity.EXTRA_START_VISUAL_MODE, true))
                    },
                    onOpenInterpreter = { startActivity(Intent(this, InterpreterActivity::class.java)) },
                    onOpenVision = { startActivity(Intent(this, LiveVisionActivity::class.java)) }
                )
            }
        }
    }
}

@Composable
private fun JarvisLabScreen(
    appVersion: String,
    accentColor: Color,
    backgroundColor: Color,
    onOpenChat: () -> Unit,
    onOpenVisualMode: () -> Unit,
    onOpenInterpreter: () -> Unit,
    onOpenVision: () -> Unit
) {
    val panelColor = backgroundColor.copy(alpha = 0.94f)
    val motion = rememberInfiniteTransition(label = "reactor")
    val rotation by motion.animateFloat(0f, 360f, infiniteRepeatable(tween(18000, easing = LinearEasing)), label = "rotation")
    val pulse by motion.animateFloat(.72f, 1f, infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "pulse")

    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF0B1B2B), backgroundColor, Color(0xFF07121E))))
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("J.A.R.V.I.S", color = accentColor, fontSize = 23.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp)
                Text("PERSONAL AI SYSTEM", color = Muted, fontSize = 9.sp, letterSpacing = 2.2.sp)
            }
            Surface(color = Color(0xFF102638), shape = CircleShape, border = androidx.compose.foundation.BorderStroke(1.dp, accentColor.copy(alpha = .28f))) {
                Row(Modifier.padding(horizontal = 11.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).background(accentColor, CircleShape))
                    Spacer(Modifier.width(7.dp))
                    Text("READY", color = accentColor, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Surface(Modifier.fillMaxWidth(), color = Color(0xFF0A1724), shape = RoundedCornerShape(24.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, accentColor.copy(alpha = .28f))) {
            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(190.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val c = Offset(size.width / 2f, size.height / 2f)
                        val r = size.minDimension * .39f
                        drawCircle(accentColor.copy(alpha = .045f * pulse), r * 1.28f)
                        drawCircle(accentColor.copy(alpha = .20f), r, style = Stroke(1.2.dp.toPx()))
                        drawCircle(Color(0xFF24536A), r * .78f, style = Stroke(1.dp.toPx()))
                        drawCircle(accentColor.copy(alpha = .32f), r * .56f, style = Stroke(2.dp.toPx()))
                        rotate(rotation, c) {
                            drawArc(accentColor, 12f, 66f, false, Offset(c.x-r,c.y-r), androidx.compose.ui.geometry.Size(r*2,r*2), style = Stroke(3.dp.toPx()))
                            drawArc(Color(0xFF258FB4), 185f, 52f, false, Offset(c.x-r*.78f,c.y-r*.78f), androidx.compose.ui.geometry.Size(r*1.56f,r*1.56f), style = Stroke(2.dp.toPx()))
                            drawArc(accentColor.copy(alpha=.65f), 278f, 28f, false, Offset(c.x-r*1.12f,c.y-r*1.12f), androidx.compose.ui.geometry.Size(r*2.24f,r*2.24f), style = Stroke(2.dp.toPx()))
                        }
                        drawCircle(Color(0xFF0B3A50), r*.37f, c)
                        drawCircle(accentColor.copy(alpha=.8f*pulse), r*.27f, c, style=Stroke(2.dp.toPx()))
                        drawCircle(Color.White.copy(alpha=.9f), r*.08f, c)
                        drawCircle(accentColor, 3.dp.toPx(), Offset(c.x,c.y-r))
                        drawCircle(accentColor.copy(alpha=.8f), 2.5.dp.toPx(), Offset(c.x+r*.92f,c.y+r*.2f))
                        drawCircle(accentColor.copy(alpha=.8f), 2.5.dp.toPx(), Offset(c.x-r*.82f,c.y-r*.55f))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("JARVIS", color = Color(0xFFB4F2FF), fontSize = 10.sp, letterSpacing = 3.sp)
                        Text("AI", color = Color.White, fontSize = 43.sp, fontWeight = FontWeight.ExtraLight)
                        Text("CORE ACTIVE", color = accentColor, fontSize = 8.sp, letterSpacing = 2.sp)
                    }
                }
                Text("Your personal assistant is ready.", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text("Voice  •  AI chat  •  Vision  •  Device tools", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 5.dp))
                Spacer(Modifier.height(14.dp))
                Button(onClick = onOpenChat, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF087A9B), contentColor = Color.White)) {
                    Icon(Icons.Filled.Chat, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(9.dp))
                    Text("OPEN JARVIS", fontWeight = FontWeight.Bold, letterSpacing = 1.8.sp)
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("SYSTEM MODULES", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Spacer(Modifier.weight(1f))
            Text("4 AVAILABLE", color = Muted, fontSize = 9.sp, letterSpacing = 1.sp)
        }
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ModuleCard("AI ASSISTANT", "Chat, voice conversations and phone commands",
                "xKiro Qwen • Hey JARVIS • Hands-free sessions",
                { Icon(Icons.Filled.Chat, null, tint = accentColor) }, Modifier.fillMaxWidth(), onOpenChat, accentColor, panelColor)
            ModuleCard("VISUAL ASSISTANT", "Text-first control with a living particle core",
                "Screen context • photos • files • visual search • phone tools",
                { Icon(Icons.Filled.CameraAlt, null, tint = Color(0xFF80E8A6)) }, Modifier.fillMaxWidth(), onOpenVisualMode, accentColor, panelColor)
            ModuleCard("LIVE TRANSLATOR", "Two-way voice translation",
                "Type language names • Farsi and English voices included",
                { Icon(Icons.Filled.Translate, null, tint = accentColor) }, Modifier.fillMaxWidth(), onOpenInterpreter, accentColor, panelColor)
            ModuleCard("LIVE VISION", "Ask questions about what your camera sees",
                "Live camera • Follow-up questions • Visual search",
                { Icon(Icons.Filled.CameraAlt, null, tint = accentColor) }, Modifier.fillMaxWidth(), onOpenVision, accentColor, panelColor)
        }

        Spacer(Modifier.height(20.dp))
        Text("SYSTEM OVERVIEW", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            letterSpacing = 1.5.sp, modifier = Modifier.align(Alignment.Start))
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().background(panelColor, RoundedCornerShape(16.dp))
            .border(1.dp, Color(0xFF1B3548), RoundedCornerShape(16.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp)) {
            SystemLine("AI ENGINE", "Qwen 3.8 Omni Flash (Free)", "xKIRO", Green)
            SystemLine("VOICE INPUT", "Whisper multilingual recognition", "CLOUDFLARE", accentColor)
            SystemLine("VOICE OUTPUT", "Offline English + Farsi voices", "ON DEVICE", Green)
            SystemLine("CONNECTION", "Encrypted HTTPS", "SECURE", Green)
            SystemLine("PRIVACY", "No saved cloud chat history", "LOCAL SETTINGS", accentColor)
        }
        Spacer(Modifier.height(14.dp))
        Surface(color = Color(0xFF0B1722), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.GraphicEq, null, tint = accentColor, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("VOICE INTERACTION", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text("Microphone access is requested when you use voice features.", color = Muted, fontSize = 10.sp)
                }
                Icon(Icons.Filled.Bolt, null, tint = accentColor)
            }
        }
        Text("JARVIS v$appVersion  •  FREE AI ALLOWANCE  •  NO API KEY IN APP",
            color = Color(0xFF526A7D), fontSize = 8.sp, letterSpacing = 1.sp,
            modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
    }
}

@Composable
private fun ModuleCard(
    title: String,
    subtitle: String,
    detail: String,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    accentColor: Color = Cyan,
    panelColor: Color = Panel
) {
    Surface(modifier.clickable(onClick = onClick), color = panelColor, shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, accentColor.copy(alpha = 0.2f))) {
        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(Modifier.size(34.dp).background(Color(0xFF123448), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) { icon() }
            Text(title, color = accentColor, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = .8.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = Muted, fontSize = 9.sp, lineHeight = 13.sp)
        }
    }
}

@Composable
private fun SystemLine(label: String, value: String, status: String, statusColor: Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Muted, fontSize = 8.sp, letterSpacing = 1.2.sp)
            Text(value, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 3.dp))
        }
        Text(status, color = statusColor, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = .8.sp)
    }
}
