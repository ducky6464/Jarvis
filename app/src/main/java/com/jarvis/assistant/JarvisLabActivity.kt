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
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF020807), backgroundColor, Color(0xFF010403))))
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

        Spacer(Modifier.height(8.dp))
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            JarvisParticleGlobe(
                modifier = Modifier.fillMaxWidth().height(292.dp),
                state = JarvisGlobeState.IDLE,
                compact = false
            )
            Text(
                "J.A.R.V.I.S",
                color = Color(0xFFB7F8D8),
                fontSize = 22.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 4.sp
            )
            Text(
                "PERSONAL AI SYSTEM",
                color = Color(0xFF72B99A),
                fontSize = 9.sp,
                letterSpacing = 2.2.sp
            )
            Text(
                "VOICE  •  VISION  •  DEVICE CONTROL",
                color = Color(0xFF789B8C),
                fontSize = 9.sp,
                letterSpacing = 1.1.sp,
                modifier = Modifier.padding(top = 9.dp)
            )
            Spacer(Modifier.height(15.dp))
            Button(
                onClick = onOpenChat,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF176D4B),
                    contentColor = Color.White
                )
            ) {
                Icon(Icons.Filled.Chat, null, Modifier.size(18.dp))
                Spacer(Modifier.width(9.dp))
                Text("OPEN JARVIS", fontWeight = FontWeight.Bold, letterSpacing = 1.8.sp)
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
            SystemLine("FAST AI + VISION", "Qwen 3.8 Omni Flash (Free)", "xKIRO", Green)
            SystemLine("DEEP TASK AI", "Qwen 3.8 Max (Free)", "xKIRO", Green)
            SystemLine("VOICE INPUT", "Whisper multilingual recognition", "CLOUDFLARE", accentColor)
            SystemLine("VOICE OUTPUT", "xKiro natural voice + Android backup", "ONLINE", Green)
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


internal enum class JarvisGlobeState {
    IDLE, LISTENING, THINKING, SPEAKING
}

private data class JarvisGlobePoint(val x: Float, val y: Float, val z: Float)
private data class JarvisProjectedPoint(val position: Offset, val depth: Float)

@Composable
internal fun JarvisParticleGlobe(
    modifier: Modifier = Modifier,
    state: JarvisGlobeState = JarvisGlobeState.IDLE,
    compact: Boolean = false
) {
    val transition = rememberInfiniteTransition(label = "jarvis_particle_globe")
    val rotationDuration = when (state) {
        JarvisGlobeState.IDLE -> 26000
        JarvisGlobeState.LISTENING -> 8500
        JarvisGlobeState.THINKING -> 6500
        JarvisGlobeState.SPEAKING -> 7600
    }
    val pulseDuration = when (state) {
        JarvisGlobeState.IDLE -> 1900
        JarvisGlobeState.LISTENING -> 480
        JarvisGlobeState.THINKING -> 720
        JarvisGlobeState.SPEAKING -> 560
    }
    val pulseMax = when (state) {
        JarvisGlobeState.IDLE -> 1.025f
        JarvisGlobeState.LISTENING -> 1.17f
        JarvisGlobeState.THINKING -> 1.12f
        JarvisGlobeState.SPEAKING -> 1.15f
    }
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(rotationDuration, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "globe_rotation"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = pulseMax,
        animationSpec = infiniteRepeatable(
            animation = tween(pulseDuration, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "globe_pulse"
    )
    val points = remember { makeJarvisGlobePoints(82) }
    val edges = remember(points) { makeJarvisGlobeEdges(points) }
    val networkColor = when (state) {
        JarvisGlobeState.THINKING -> Color(0xFF63DCD2)
        JarvisGlobeState.LISTENING -> Color(0xFF68FFB5)
        JarvisGlobeState.SPEAKING -> Color(0xFF71F4CE)
        JarvisGlobeState.IDLE -> Color(0xFF39E6A0)
    }

    Canvas(modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension * if (compact) 0.34f else 0.405f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    networkColor.copy(alpha = 0.16f),
                    Color(0xFF063226).copy(alpha = 0.09f),
                    Color.Transparent
                ),
                center = center,
                radius = radius * 1.75f
            ),
            radius = radius * 1.75f,
            center = center
        )
        val angleY = rotation * (kotlin.math.PI.toFloat() / 180f)
        val angleX = kotlin.math.sin(angleY * 0.37f) * 0.34f
        val cosY = kotlin.math.cos(angleY)
        val sinY = kotlin.math.sin(angleY)
        val cosX = kotlin.math.cos(angleX)
        val sinX = kotlin.math.sin(angleX)
        val projected = ArrayList<JarvisProjectedPoint>(points.size)

        points.forEach { point ->
            val rotatedX = point.x * cosY + point.z * sinY
            val rotatedZ = -point.x * sinY + point.z * cosY
            val rotatedY = point.y * cosX - rotatedZ * sinX
            val depthZ = point.y * sinX + rotatedZ * cosX
            val perspective = 1.12f / (1.62f - depthZ * 0.34f)
            val scale = radius * pulse * perspective
            projected += JarvisProjectedPoint(
                position = Offset(center.x + rotatedX * scale, center.y + rotatedY * scale),
                depth = ((depthZ + 1f) * 0.5f).coerceIn(0f, 1f)
            )
        }

        edges.forEach { (from, to) ->
            val a = projected[from]
            val b = projected[to]
            val visibility = ((a.depth + b.depth) * 0.5f).coerceIn(0f, 1f)
            val alpha = (0.035f + visibility * 0.23f) *
                if (state == JarvisGlobeState.IDLE) 0.82f else 1f
            drawLine(
                color = networkColor.copy(alpha = alpha),
                start = a.position,
                end = b.position,
                strokeWidth = size.minDimension * 0.00145f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round
            )
        }

        projected.forEachIndexed { index, point ->
            val shimmer = 0.74f + 0.26f * kotlin.math.sin(rotation * 0.045f + index * 1.71f)
            val alpha = (0.17f + point.depth * 0.78f) * shimmer
            val dotRadius = size.minDimension *
                (0.0023f + point.depth * 0.0034f) *
                if (compact) 0.95f else 1f
            if (point.depth > 0.68f) {
                drawCircle(
                    color = Color(0xFF9AFFD2).copy(alpha = alpha * 0.18f),
                    radius = dotRadius * 3.1f,
                    center = point.position
                )
            }
            drawCircle(
                color = Color(0xFF8BFFC9).copy(alpha = alpha),
                radius = dotRadius,
                center = point.position
            )
        }

        drawCircle(
            color = networkColor.copy(alpha = 0.12f),
            radius = radius * 1.015f * pulse,
            center = center,
            style = Stroke(width = size.minDimension * 0.0012f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF8CFFD0).copy(alpha = 0.20f), Color.Transparent),
                center = center,
                radius = radius * 0.33f
            ),
            radius = radius * 0.33f,
            center = center
        )
    }
}

private fun makeJarvisGlobePoints(count: Int): List<JarvisGlobePoint> {
    val goldenAngle = kotlin.math.PI.toFloat() * (3f - kotlin.math.sqrt(5f))
    return List(count) { index ->
        val y = 1f - 2f * (index + 0.5f) / count
        val ringRadius = kotlin.math.sqrt((1f - y * y).coerceAtLeast(0f))
        val angle = goldenAngle * index
        JarvisGlobePoint(
            x = kotlin.math.cos(angle) * ringRadius,
            y = y,
            z = kotlin.math.sin(angle) * ringRadius
        )
    }
}

private fun makeJarvisGlobeEdges(points: List<JarvisGlobePoint>): List<Pair<Int, Int>> {
    val edges = linkedSetOf<Pair<Int, Int>>()
    points.indices.forEach { index ->
        val nearest = points.indices
            .asSequence()
            .filter { it != index }
            .map { other ->
                val a = points[index]
                val b = points[other]
                val dx = a.x - b.x
                val dy = a.y - b.y
                val dz = a.z - b.z
                other to (dx * dx + dy * dy + dz * dz)
            }
            .sortedBy { it.second }
            .take(3)
            .map { it.first }
        nearest.forEach { other ->
            edges += minOf(index, other) to maxOf(index, other)
        }
    }
    return edges.toList()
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
