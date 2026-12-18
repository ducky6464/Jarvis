package com.jarvis.assistant

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

private fun encodeVisionFrame(file: File): String {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("The camera produced an unreadable image.")

    var sampleSize = 1
    val largestSide = maxOf(bounds.outWidth, bounds.outHeight)
    while (largestSide / sampleSize > 1280) sampleSize *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    val decoded = BitmapFactory.decodeFile(file.absolutePath, options)
        ?: throw IOException("The camera frame could not be decoded.")
    val scale = minOf(1f, 1280f / maxOf(decoded.width, decoded.height))
    val resized = if (scale < 1f) {
        Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1), true)
    } else decoded
    try {
        val bytes = ByteArrayOutputStream()
        if (!resized.compress(Bitmap.CompressFormat.JPEG, 68, bytes)) {
            throw IOException("The camera frame could not be compressed.")
        }
        val encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        if (encoded.length > 5_500_000) throw IOException("The camera frame is still too large. Try moving closer to the subject.")
        return "data:image/jpeg;base64,$encoded"
    } finally {
        if (resized !== decoded) resized.recycle()
        decoded.recycle()
    }
}
class LiveVisionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { LiveVisionScreen(onClose = { finish() }) }
    }
}

@Composable
private fun LiveVisionScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val activity = context as ComponentActivity
    val scope = rememberCoroutineScope()
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var question by remember { mutableStateOf("Describe what you can see.") }
    var answer by remember { mutableStateOf("Point the back camera at something and ask JARVIS about it.") }
    var busy by remember { mutableStateOf(false) }
    val cameraProviderState = remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        if (!granted) cameraError = "Camera permission is needed for Live Vision."
    }

    BackHandler(onBack = onClose)

    LaunchedEffect(hasPermission) {
        if (hasPermission) {
            cameraError = null
            val providerFuture = ProcessCameraProvider.getInstance(context)
            providerFuture.addListener({
                try {
                    val provider = providerFuture.get()
                    cameraProviderState.value = provider
                    val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setJpegQuality(68)
                        .build()
                    provider.unbindAll()
                    provider.bindToLifecycle(activity as LifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                    imageCapture = capture
                } catch (error: Exception) {
                    cameraError = "Could not start the back camera: ${error.localizedMessage ?: "camera unavailable"}"
                }
            }, ContextCompat.getMainExecutor(context))
        }
    }

    DisposableEffect(Unit) {
        onDispose { cameraProviderState.value?.unbindAll() }
    }

    Column(
        Modifier.fillMaxSize().background(Color(0xFF07111D)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("J.A.R.V.I.S", color = Color(0xFF7CEBFF), style = MaterialTheme.typography.titleLarge)
                Text("LIVE VISION • BACK CAMERA", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
            }
            TextButton(onClick = onClose) { Text("Close") }
        }

        if (hasPermission) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxWidth().weight(1f)
            )
        } else {
            Column(
                Modifier.fillMaxWidth().weight(1f).background(Color(0xFF102437)),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("Camera permission is required to use Live Vision.", color = Color.White)
                Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                    Text("Allow camera")
                }
            }
        }

        cameraError?.let { Text(it, color = Color(0xFFFF8A80)) }
        OutlinedTextField(
            value = question,
            onValueChange = { question = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Ask JARVIS about what the camera sees") },
            maxLines = 2
        )
        Button(
            onClick = {
                val capture = imageCapture
                if (capture == null || busy) {
                    answer = "The camera is still starting. Try again in a moment."
                } else {
                    busy = true
                    answer = "Looking at the camera view…"
                    val photoFile = File(context.cacheDir, "jarvis-live-frame-${System.currentTimeMillis()}.jpg")
                    val output = ImageCapture.OutputFileOptions.Builder(photoFile).build()
                    capture.takePicture(output, ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                            scope.launch {
                                try {
                                    val imageData = withContext(Dispatchers.IO) {
                                        encodeVisionFrame(photoFile)
                                    }
                                    val prompt = question.trim().ifBlank { "Describe what you can see in this camera image." }
                                    answer = CloudAiClient.reply(prompt, emptyList(), "under18", imageData)
                                } catch (error: Exception) {
                                    JarvisErrorReporter.report(
                                        context,
                                        "Live Vision",
                                        error,
                                        "Check that the Workers AI daily allowance is available and that the configured vision model is responding. Review the matching diagnostic report in Cloudflare Worker logs."
                                    )
                                    answer = "I couldn't analyze that camera frame: ${error.localizedMessage ?: "unknown error"}. A technical diagnostic report was sent without the camera image."
                                } finally {
                                    photoFile.delete()
                                    busy = false
                                }
                            }
                        }

                        override fun onError(exception: ImageCaptureException) {
                            photoFile.delete()
                            answer = "Camera capture failed: ${exception.localizedMessage ?: "unknown camera error"}"
                            busy = false
                        }
                    })
                }
            },
            enabled = hasPermission && imageCapture != null && !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (busy) "Analyzing…" else "Ask JARVIS what it sees")
        }
        Text(
            answer,
            color = Color.White,
            modifier = Modifier.fillMaxWidth().weight(0.8f).verticalScroll(rememberScrollState())
        )
        Text("A new camera frame is sent to JARVIS AI only when you press the button.", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
    }
}
