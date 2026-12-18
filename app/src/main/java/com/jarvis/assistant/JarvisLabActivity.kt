package com.jarvis.assistant

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private val Cyan = Color(0xFF58DFFF)
private val Deep = Color(0xFF050B13)

class JarvisLabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Cyan, background = Deep, surface = Color(0xFF101D2A))) {
                JarvisLabScreen(\n                    onOpenChat = { startActivity(Intent(this, MainActivity::class.java)) },\n                    onOpenInterpreter = { startActivity(Intent(this, InterpreterActivity::class.java)) }\n                )
            }
        }
    }
}

@Composable
private fun JarvisLabScreen(onOpenChat: () -> Unit, onOpenInterpreter: () -> Unit) {
    var angle by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            angle = (angle + 1.2f) % 360f
            delay(16)
        }
    }
    Column(
        modifier = Modifier.fillMaxSize().background(Deep).padding(horizontal = 22.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("J.A.R.V.I.S", color = Cyan, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
            Text("CLOUD AI READY", color = Color(0xFF8DEFC2), fontSize = 10.sp, letterSpacing = 1.5.sp)
        }
        Text("ADVANCED RESEARCH INTERFACE", color = Color(0xFF7896AC), fontSize = 10.sp, letterSpacing = 2.sp, modifier = Modifier.align(Alignment.Start).padding(top = 5.dp))
        Spacer(Modifier.height(24.dp))
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
                val c = center
                val radius = size.minDimension * 0.43f
                drawCircle(Cyan.copy(alpha = 0.08f), radius = radius * 1.12f)
                drawCircle(Cyan.copy(alpha = 0.22f), radius = radius, style = Stroke(width = 1.2.dp.toPx()))
                drawCircle(Cyan.copy(alpha = 0.14f), radius = radius * 0.76f, style = Stroke(width = 1.dp.toPx()))
                drawCircle(Color(0xFF15384C), radius = radius * 0.49f, style = Stroke(width = 2.dp.toPx()))
                rotate(angle, c) {
                    drawArc(Cyan.copy(alpha = 0.9f), 12f, 76f, false,
                        topLeft = Offset(c.x-radius, c.y-radius), size = androidx.compose.ui.geometry.Size(radius*2, radius*2),
                        style = Stroke(width = 3.dp.toPx()))
                    drawArc(Color(0xFF2A8EB2), 190f, 42f, false,
                        topLeft = Offset(c.x-radius*0.76f, c.y-radius*0.76f), size = androidx.compose.ui.geometry.Size(radius*1.52f, radius*1.52f),
                        style = Stroke(width = 2.dp.toPx()))
                    drawArc(Cyan.copy(alpha = 0.7f), 275f, 28f, false,
                        topLeft = Offset(c.x-radius*0.91f, c.y-radius*0.91f), size = androidx.compose.ui.geometry.Size(radius*1.82f, radius*1.82f),
                        style = Stroke(width = 4.dp.toPx()))
                }
                drawCircle(Cyan.copy(alpha = 0.85f), radius = radius * 0.28f)
                drawCircle(Color(0xFF071521), radius = radius * 0.245f)
                drawCircle(Cyan.copy(alpha = 0.7f), radius = radius * 0.19f, style = Stroke(width = 2.dp.toPx()))
                drawCircle(Color.White.copy(alpha = 0.8f), radius = 3.dp.toPx(), center = Offset(c.x, c.y-radius))
                drawCircle(Cyan.copy(alpha = 0.8f), radius = 2.5.dp.toPx(), center = Offset(c.x+radius*0.7f, c.y+radius*0.2f))
                drawCircle(Cyan.copy(alpha = 0.8f), radius = 2.5.dp.toPx(), center = Offset(c.x-radius*0.6f, c.y-radius*0.55f))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("JARVIS", color = Color(0xFF8BCDE0), fontSize = 10.sp, letterSpacing = 3.sp)
                Text("AI", color = Color.White, fontSize = 42.sp, fontWeight = FontWeight.Light)
                Text("GRANITE 4.0", color = Cyan, fontSize = 9.sp, letterSpacing = 2.sp)
            }
        }
        Text("JARVIS ASSISTANT", color = Cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
        Text("CLOUD AI  •  CONNECTED", color = Color(0xFF7896AC), fontSize = 9.sp, letterSpacing = 1.2.sp, modifier = Modifier.padding(top = 7.dp))
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LabReadout("AI MODEL", "GRANITE 4.0", Modifier.weight(1f))
            LabReadout("NETWORK", "ONLINE", Modifier.weight(1f))
            LabReadout("SECURITY", "HTTPS", Modifier.weight(1f))
        }
        Spacer(Modifier.height(22.dp))
        Button(onClick = onOpenChat, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E526B), contentColor = Color.White)) {
            Text("OPEN JARVIS", letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        }
        Button(onClick = onOpenInterpreter, modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(50.dp), shape = RoundedCornerShape(12.dp),\n            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF123448), contentColor = Cyan)) {\n            Text("OPEN LIVE INTERPRETER", letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)\n        }\n        Text("FREE DAILY AI ALLOWANCE • NO API KEY IN APP", color = Color(0xFF526A7D), fontSize = 9.sp, modifier = Modifier.padding(top = 9.dp))
    }
}

@Composable
private fun LabReadout(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.background(Color(0xFF0D1823), RoundedCornerShape(8.dp)).padding(10.dp)) {
        Text(label, color = Color(0xFF718FA5), fontSize = 8.sp, letterSpacing = 1.sp)
        Text(value, color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
    }
}
