package app.harvester.companion

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.browser.BrowserDownloadAlertDialog
import app.harvester.companion.browser.BrowserRenameDownloadDialog
import app.harvester.companion.browser.menu.ContextMenuActions
import app.harvester.companion.browser.menu.OcrResultDialog
import app.harvester.companion.core.downloads.UhDownloadPromptController
import app.harvester.companion.core.network.UhHttpClient
import app.harvester.companion.startup.MlKitLazyInit
import app.harvester.companion.theme.UHTheme
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Fullscreen Material 3 Compose Image Viewer with pinch-to-zoom, double-tap zoom,
 * pan gestures, and quick Download (remote only) / Copy Image / Share / OCR actions.
 */
class ImagePreviewActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        val extraUrl = intent.getStringExtra("url")?.trim()
        val dataUri = intent.data
        val imageUrl = extraUrl?.takeIf { it.isNotBlank() } ?: dataUri?.toString().orEmpty()
        val referer = intent.getStringExtra("referer")
        val title = intent.getStringExtra("title")
        val parsedUri = runCatching { dataUri ?: Uri.parse(imageUrl) }.getOrNull()
        val scheme = parsedUri?.scheme?.lowercase().orEmpty()
        val isLocalUri = scheme == "content" || scheme == "file"

        if (imageUrl.isBlank()) {
            finish()
            return
        }

        setContent {
            UHTheme(
                lightStatusBarOverride = false,
                lightNavigationBarOverride = false,
            ) {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                var scale by remember { mutableFloatStateOf(1f) }
                var offset by remember { mutableStateOf(Offset.Zero) }
                var showChrome by remember { mutableStateOf(true) }
                var ocrText by remember { mutableStateOf<String?>(null) }
                var isBusy by remember { mutableStateOf(false) }
                var resolvedLocalName by remember { mutableStateOf<String?>(null) }
                val renamePrompt by UhDownloadPromptController.renamePrompt.collectAsState()
                val downloadAlert by UhDownloadPromptController.alertState.collectAsState()

                DisposableEffect(Unit) {
                    UhDownloadPromptController.acquireUiHost()
                    onDispose { UhDownloadPromptController.releaseUiHost() }
                }

                LaunchedEffect(parsedUri, isLocalUri, title) {
                    if (isLocalUri && parsedUri != null && title.isNullOrBlank() && scheme == "content") {
                        val queried = withContext(Dispatchers.IO) {
                            runCatching {
                                context.contentResolver.query(
                                    parsedUri,
                                    arrayOf(OpenableColumns.DISPLAY_NAME),
                                    null,
                                    null,
                                    null,
                                )?.use { c -> if (c.moveToFirst()) c.getString(0)?.trim() else null }
                            }.getOrNull()
                        }
                        if (!queried.isNullOrBlank()) resolvedLocalName = queried
                    }
                }

                val displayName = remember(imageUrl, title, resolvedLocalName) {
                    resolvedLocalName?.takeIf { it.isNotBlank() }
                        ?: ContextMenuActions.resolveDisplayFilename(imageUrl, title, "image", "jpg")
                }

                val imageRequest = remember(imageUrl, referer, isLocalUri, parsedUri) {
                    ImageRequest.Builder(context)
                        .data(if (isLocalUri && parsedUri != null) parsedUri else imageUrl)
                        .apply {
                            if (!isLocalUri) {
                                addHeader("User-Agent", UhHttpClient.DEFAULT_USER_AGENT)
                                if (!referer.isNullOrBlank() && referer.startsWith("http")) {
                                    addHeader("Referer", referer)
                                }
                            }
                        }
                        .crossfade(true)
                        .build()
                }

                BrowserRenameDownloadDialog(
                    state = renamePrompt,
                    onDismiss = { UhDownloadPromptController.dismissRenamePrompt() },
                )

                BrowserDownloadAlertDialog(
                    state = downloadAlert,
                    onDismiss = { UhDownloadPromptController.dismissAlert() },
                )

                if (ocrText != null) {
                    OcrResultDialog(
                        extractedText = ocrText.orEmpty(),
                        onSearchWeb = { query ->
                            val components = (context.applicationContext as UHApp).components
                            val searchUrl = SearchEnginePrefs.getSearchUrl(context, query)
                            val newTabId = components.useCases.tabsUseCases.addTab(searchUrl, selectTab = true)
                            startActivity(
                                Intent(this@ImagePreviewActivity, HomeActivity::class.java).apply {
                                    putExtra(HomeActivity.EXTRA_SELECT_TAB_ID, newTabId)
                                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                },
                            )
                            finish()
                        },
                        onDismiss = { ocrText = null },
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { showChrome = !showChrome },
                                onDoubleTap = {
                                    if (scale > 1.05f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.5f
                                    }
                                },
                            )
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                scale = nextScale
                                offset = if (nextScale <= 1.01f) {
                                    Offset.Zero
                                } else {
                                    offset + pan
                                }
                            }
                        },
                ) {
                    SubcomposeAsyncImage(
                        model = imageRequest,
                        contentDescription = displayName,
                        contentScale = ContentScale.Fit,
                        loading = {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                            }
                        },
                        error = {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Failed to load image", color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            },
                    )

                    if (showChrome) {
                        // Top bar
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .background(Color.Black.copy(alpha = 0.55f))
                                .statusBarsPadding()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            IconButton(
                                onClick = { finish() },
                                modifier = Modifier.testTag("image_preview_close_button"),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = uhIconPainter(id = UhIconId.UH_IC_CLOSE_24),
                                        contentDescription = "Close",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Text(
                                text = displayName,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        // Floating Bottom Action Bar
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = Color(0xCC16161D),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(bottom = 18.dp, start = 20.dp, end = 20.dp)
                                .border(0.7.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(24.dp)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (!isLocalUri) {
                                    IconButton(
                                        enabled = !isBusy,
                                        modifier = Modifier.testTag("image_preview_download_button"),
                                        onClick = {
                                            ContextMenuActions.enqueueSmartDownload(
                                                context = context,
                                                url = imageUrl,
                                                title = title,
                                                fallbackPrefix = "image",
                                                defaultMime = "image/jpeg",
                                                defaultExt = "jpg",
                                                referer = referer,
                                            )
                                        },
                                    ) {
                                        Icon(
                                            painter = uhIconPainter(id = UhIconId.UH_IC_DOWNLOADS_24),
                                            contentDescription = "Download image",
                                            tint = Color.White,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                IconButton(
                                    enabled = !isBusy,
                                    modifier = Modifier.testTag("image_preview_copy_button"),
                                    onClick = {
                                        isBusy = true
                                        scope.launch {
                                            if (isLocalUri && parsedUri != null) {
                                                copyLocalImageToClipboard(context, parsedUri)
                                            } else {
                                                ContextMenuActions.copyImageBitmapToClipboard(context, imageUrl, referer)
                                            }
                                            isBusy = false
                                        }
                                    },
                                ) {
                                    Icon(
                                        painter = uhIconPainter(id = UhIconId.UH_IC_COPY_24),
                                        contentDescription = "Copy image",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                IconButton(
                                    enabled = !isBusy,
                                    modifier = Modifier.testTag("image_preview_ocr_button"),
                                    onClick = {
                                        isBusy = true
                                        scope.launch {
                                            val res = if (isLocalUri && parsedUri != null) {
                                                extractTextFromLocalImage(context, parsedUri)
                                            } else {
                                                ContextMenuActions.extractTextFromImage(imageUrl, referer)
                                            }
                                            isBusy = false
                                            val txt = res.getOrNull().orEmpty()
                                            if (txt.isNotBlank()) ocrText = txt
                                            else Toast.makeText(context, "No text found", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                ) {
                                    Icon(
                                        painter = uhIconPainter(id = UhIconId.UH_IC_OCR_TEXT_24),
                                        contentDescription = "Extract text",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                IconButton(
                                    enabled = !isBusy,
                                    modifier = Modifier.testTag("image_preview_share_button"),
                                    onClick = {
                                        isBusy = true
                                        scope.launch {
                                            if (isLocalUri && parsedUri != null) {
                                                shareLocalImageUri(context, parsedUri, intent.type)
                                            } else {
                                                ContextMenuActions.shareImageFile(context, imageUrl, referer)
                                            }
                                            isBusy = false
                                        }
                                    },
                                ) {
                                    Icon(
                                        painter = uhIconPainter(id = UhIconId.UH_IC_SHARE_24),
                                        contentDescription = "Share image",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun copyLocalImageToClipboard(context: Context, uri: Uri) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newUri(context.contentResolver, "Image", uri))
            Toast.makeText(context, "Image copied to clipboard", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "Could not copy image", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareLocalImageUri(context: Context, uri: Uri, rawMime: String?) {
        val mime = rawMime?.takeIf { it.startsWith("image/") } ?: "image/*"
        runCatching {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(share, "Share image"))
        }.onFailure {
            Toast.makeText(context, "Could not share image", Toast.LENGTH_SHORT).show()
        }
    }

    private suspend fun extractTextFromLocalImage(context: Context, uri: Uri): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val input = InputImage.fromFilePath(context, uri)
                if (!MlKitLazyInit.ensureInitialized()) return@runCatching ""
                suspendCancellableCoroutine { cont ->
                    val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    val closed = AtomicBoolean(false)
                    val closeOnce = {
                        if (closed.compareAndSet(false, true)) runCatching { recognizer.close() }
                    }
                    cont.invokeOnCancellation { closeOnce() }
                    recognizer.process(input)
                        .addOnSuccessListener { vision ->
                            closeOnce()
                            if (cont.isActive) cont.resume(vision.text.orEmpty().trim())
                        }
                        .addOnFailureListener {
                            closeOnce()
                            if (cont.isActive) cont.resume("")
                        }
                        .addOnCanceledListener {
                            closeOnce()
                            if (cont.isActive) cont.resume("")
                        }
                }
            }
        }
}
