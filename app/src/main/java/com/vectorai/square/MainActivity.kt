package com.vectorai.square

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val android.content.Context.dataStore by preferencesDataStore(name = "vectorai_settings")
private val USER_NAME = stringPreferencesKey("user_name")
private val GLOBE_TIP_SHOWN = androidx.datastore.preferences.core.booleanPreferencesKey("globe_tip_shown")
private val Red = Color(0xFFFF343B)
private val ACCENT = stringPreferencesKey("accent_color")

private val AccentOptions = listOf(
    "#FF3030", "#FF7A30", "#FFD130", "#55C878",
    "#35B9E9", "#657BFF", "#B66BDF"
)

private fun parseAccent(value: String): Color = try {
    Color(android.graphics.Color.parseColor(value))
} catch (_: IllegalArgumentException) {
    Color(0xFFFF3030)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK
        // Keep the screen layout fixed when the keyboard opens.
        // The message composer handles the keyboard inset independently.
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        setContent { VectorAIApp() }
    }
}

private data class ChatMessage(val text: String, val fromUser: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VectorAIApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val userName by context.dataStore.data.map { it[USER_NAME] ?: "" }
        .collectAsState(initial = "")
    val accentHex by context.dataStore.data.map { it[ACCENT] ?: AccentOptions[0] }
        .collectAsState(initial = AccentOptions[0])
    val globeTipShown by context.dataStore.data.map { it[GLOBE_TIP_SHOWN] ?: false }
        .collectAsState(initial = false)
    var deepThinking by remember { mutableStateOf(false) }
    var modelReady by remember { mutableStateOf(false) }
    var modelLoaded by remember { mutableStateOf(false) }
    var isGenerating by remember { mutableStateOf(false) }
    var generationStatus by remember { mutableStateOf("") }
    var modelDownloading by remember { mutableStateOf(false) }
    var modelDownloaded by remember { mutableLongStateOf(0L) }
    var modelTotal by remember { mutableLongStateOf(0L) }
    var modelSpeed by remember { mutableLongStateOf(0L) }
    var modelDownloadError by remember { mutableStateOf("") }
    var modelDownloadJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(Unit) {
        modelReady = ModelDownloader.isModelReady(context)
        if (!modelReady) modelDownloaded = ModelDownloader.partialBytes(context)
    }
    val accent = parseAccent(accentHex)

    var nameInput by remember(userName) { mutableStateOf(userName) }
    LaunchedEffect(userName, globeTipShown) {
        if (userName.isNotBlank() && !globeTipShown) {
            kotlinx.coroutines.delay(5000)
            context.dataStore.edit { it[GLOBE_TIP_SHOWN] = true }
        }
    }
    var selectedPage by remember { mutableStateOf("chat") }
    var draft by remember { mutableStateOf("") }
    var chatNumber by remember { mutableIntStateOf(1) }
    val messages = remember { mutableStateListOf<ChatMessage>() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = accent,
            onPrimary = Color.White,
            background = Color(0xFF050505),
            surface = Color(0xFF101010),
            surfaceVariant = Color(0xFF1B1B1B),
            onBackground = Color.White,
            onSurface = Color.White
        )
    ) {
        Box(modifier = Modifier.fillMaxSize().background(Color(0xFF050505))) {
            AnimatedGeometryBackground()
            if (userName.isBlank()) {
            OnboardingScreen(
                value = nameInput,
                onValueChange = { nameInput = it },
                accent = accent,
                onContinue = {
                    val cleanName = nameInput.trim()
                    if (cleanName.isNotEmpty()) {
                        scope.launch { context.dataStore.edit { it[USER_NAME] = cleanName } }
                    }
                }
            )
        } else {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(
                        drawerContainerColor = Color(0xFF101010),
                        modifier = Modifier.width(300.dp)
                    ) {
                        Text(
                            "VectorAI",
                            modifier = Modifier.padding(start = 22.dp, top = 28.dp, bottom = 22.dp),
                            fontSize = 25.sp,
                            fontWeight = FontWeight.Bold
                        )
                        NavigationDrawerItem(
                            label = { Text("＋  Новый чат") },
                            selected = false,
                            onClick = {
                                chatNumber++
                                messages.clear()
                                selectedPage = "chat"
                                scope.launch { drawerState.close() }
                            },
                            modifier = Modifier.padding(horizontal = 12.dp),
                            colors = NavigationDrawerItemDefaults.colors(
                                unselectedContainerColor = Color.Transparent,
                                unselectedTextColor = Color.White
                            )
                        )
                        NavigationDrawerItem(
                            label = { Text("Настройки") },
                            selected = selectedPage == "settings",
                            onClick = {
                                selectedPage = "settings"
                                scope.launch { drawerState.close() }
                            },
                            modifier = Modifier.padding(horizontal = 12.dp),
                            colors = NavigationDrawerItemDefaults.colors(
                                selectedContainerColor = Color(0xFF292020),
                                selectedTextColor = accent,
                                unselectedContainerColor = Color.Transparent,
                                unselectedTextColor = Color.White
                            )
                        )
                        Spacer(Modifier.weight(1f))

                    }
                }
            ) {
                Scaffold(
                    containerColor = Color.Transparent,
                    topBar = {
                        TopAppBar(
                            title = {
                                Text(
                                    when (selectedPage) {
                                        "settings" -> "Настройки"
                                        else -> "VectorAI"
                                    },
                                    fontWeight = FontWeight.SemiBold
                                )
                            },
                            navigationIcon = {
                                IconButton(onClick = {
                                    keyboardController?.hide()
                                    focusManager.clearFocus()
                                    scope.launch { drawerState.open() }
                                }) {
                                    Icon(Icons.Default.Menu, contentDescription = "Открыть меню")
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color.Transparent,
                                titleContentColor = Color.White,
                                navigationIconContentColor = Color.White
                            )
                        )
                    }
                ) { padding ->
                    when (selectedPage) {
                        "settings" -> SettingsScreen(
                            modifier = Modifier.padding(padding),
                            selectedAccent = accentHex,
                            onAccentSelected = { color ->
                                scope.launch { context.dataStore.edit { it[ACCENT] = color } }
                            }
                        )
                        else -> ChatScreen(
                            modifier = Modifier.padding(padding),
                            userName = userName,
                            messages = messages,
                            draft = draft,
                            onDraftChange = { draft = it },
                            onSend = {
                                val userText = draft.trim()
                                if (userText.isNotEmpty() && modelReady && !isGenerating) {
                                    messages.add(ChatMessage(userText, true))
                                    draft = ""
                                    val prompt = buildChatPrompt(messages.toList(), userName, deepThinking)
                                    isGenerating = true
                                    generationStatus = if (modelLoaded) "Обработка запроса…" else "Загрузка модели…"
                                    scope.launch {
                                        try {
                                            if (!modelLoaded) {
                                                LlamaEngine.load(context)
                                                modelLoaded = true
                                            }
                                            generationStatus = "Обработка запроса…"
                                            val answer = LlamaEngine.generate(prompt, deepThinking) { stage ->
                                                scope.launch { generationStatus = stage }
                                            }
                                            messages.add(ChatMessage(answer, false))
                                        } catch (error: Exception) {
                                            messages.add(
                                                ChatMessage(
                                                    error.message?.takeIf { it.isNotBlank() }
                                                        ?: "Не удалось получить ответ от локальной модели.",
                                                    false
                                                )
                                            )
                                        } finally {
                                            isGenerating = false
                                            generationStatus = ""
                                        }
                                    }
                                }
                            },
                            accent = accent,
                            deepThinking = deepThinking,
                            onDeepThinkingChange = { enabled ->
                                deepThinking = enabled
                                if (enabled || !globeTipShown) {
                                    scope.launch { context.dataStore.edit { it[GLOBE_TIP_SHOWN] = true } }
                                }
                            },
                            showGlobeTip = !globeTipShown,
                            modelReady = modelReady,
                            isGenerating = isGenerating,
                            generationStatus = generationStatus,
                            modelDownloading = modelDownloading,
                            modelDownloaded = modelDownloaded,
                            modelTotal = modelTotal,
                            modelSpeed = modelSpeed,
                            modelDownloadError = modelDownloadError,
                            onModelDownloadClick = {
                                if (modelDownloading) {
                                    modelDownloadJob?.cancel()
                                    modelDownloading = false
                                } else {
                                    modelDownloadError = ""
                                    modelDownloading = true
                                    modelDownloadJob = scope.launch {
                                        try {
                                            ModelDownloader.download(context) { downloaded, total, speed ->
                                                modelDownloaded = downloaded
                                                modelTotal = total
                                                modelSpeed = speed
                                            }
                                            modelReady = true
                                        } catch (_: CancellationException) {
                                            // Keep the partial file so the next attempt can resume.
                                        } catch (error: Exception) {
                                            modelDownloadError = error.message ?: "Не удалось загрузить модель"
                                        } finally {
                                            modelDownloading = false
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
        }
    }
}

private fun buildChatPrompt(messages: List<ChatMessage>, userName: String, deepThinking: Boolean): String {
    val detailInstruction = if (deepThinking) {
        "Давай более подробные и структурированные ответы: объясняй важные шаги, добавляй примеры и уточняй ограничения. Не выводи скрытые внутренние рассуждения."
    } else {
        "Отвечай кратко, понятно и по существу. Если вопрос сложный, объясни главное простыми словами."
    }
    val system = "Ты VectorAI — локальный ИИ-помощник. Отвечай на языке пользователя, по умолчанию на русском. " +
        "Будь честным: не выдумывай факты и прямо говори, если чего-то не знаешь. " +
        "Обращайся к пользователю по имени $userName. $detailInstruction"
    val history = messages.takeLast(12).joinToString("\n") { message ->
        val safeText = message.text
            .replace("<|im_start|>", "‹|im_start|›")
            .replace("<|im_end|>", "‹|im_end|›")
        if (message.fromUser) {
            "<|im_start|>user\n$safeText<|im_end|>"
        } else {
            "<|im_start|>assistant\n$safeText<|im_end|>"
        }
    }
    // Qwen3 expects /no_think after the assistant header, not inside the user message.
    return "<|im_start|>system\n$system<|im_end|>\n$history\n<|im_start|>assistant\n/no_think"
}

private fun formatRemainingTime(seconds: Long): String = when {
    seconds >= 3600 -> "${seconds / 3600} ч ${(seconds % 3600) / 60} мин"
    seconds >= 60 -> "${seconds / 60} мин"
    else -> "${seconds.coerceAtLeast(1)} сек"
}

private fun formatModelBytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) String.format(java.util.Locale.US, "%.2f ГБ", mb / 1024.0)
    else String.format(java.util.Locale.US, "%.0f МБ", mb)
}

@Composable
private fun OnboardingScreen(
    value: String,
    onValueChange: (String) -> Unit,
    accent: Color,
    onContinue: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(26.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("VectorAI", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(36.dp))
        Text("Как мне к вам обращаться?", color = Color.White, fontSize = 22.sp)
        Spacer(Modifier.height(18.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Ваше имя") },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = accent,
                cursorColor = accent,
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White
            )
        )
        Spacer(Modifier.height(18.dp))
        Button(
            onClick = onContinue,
            enabled = value.trim().isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = accent)
        ) {
            Text("Продолжить", color = Color.White)
        }
    }
}

@Composable
private fun ChatScreen(
    modifier: Modifier,
    userName: String,
    messages: List<ChatMessage>,
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    accent: Color,
    deepThinking: Boolean,
    onDeepThinkingChange: (Boolean) -> Unit,
    showGlobeTip: Boolean,
    modelReady: Boolean,
    isGenerating: Boolean,
    generationStatus: String,
    modelDownloading: Boolean,
    modelDownloaded: Long,
    modelTotal: Long,
    modelSpeed: Long,
    modelDownloadError: String,
    onModelDownloadClick: () -> Unit
) {
    val chatListState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(messages.size, isGenerating, generationStatus) {
        if (messages.isNotEmpty()) {
            val target = messages.size - 1 + if (isGenerating) 1 else 0
            chatListState.animateScrollToItem(target.coerceAtLeast(0))
        }
    }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            if (messages.isEmpty()) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Привет, $userName!", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text("Чем могу помочь?", color = Color(0xFFAAAAAA), fontSize = 16.sp)
                    if (!modelReady) {
                        Spacer(Modifier.height(28.dp))
                        Surface(
                            color = Color(0xE6151515),
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Локальная модель", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Qwen3-1.7B · около 1,28 ГБ. После загрузки модель будет храниться на телефоне и сможет работать без интернета.",
                                    color = Color(0xFFBDBDBD),
                                    fontSize = 13.sp
                                )
                                if (modelDownloading || modelDownloaded > 0L) {
                                    val progress = if (modelTotal > 0L) (modelDownloaded.toFloat() / modelTotal.toFloat()).coerceIn(0f, 1f) else 0f
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = accent,
                                        trackColor = Color(0xFF383838)
                                    )
                                    val speedText = if (modelSpeed > 0L) " · ${formatModelBytes(modelSpeed)}/с" else ""
                                    val etaText = if (modelTotal > modelDownloaded && modelSpeed > 0L) {
                                        " · осталось ${formatRemainingTime((modelTotal - modelDownloaded) / modelSpeed)}"
                                    } else ""
                                    Text(
                                        (if (modelTotal > 0L) "${formatModelBytes(modelDownloaded)} из ${formatModelBytes(modelTotal)} · ${(progress * 100).toInt()}%" else "${formatModelBytes(modelDownloaded)} загружено") + speedText + etaText,
                                        color = Color(0xFFAAAAAA),
                                        fontSize = 11.sp
                                    )
                                }
                                if (modelDownloadError.isNotBlank()) {
                                    Text(modelDownloadError, color = Color(0xFFFF7777), fontSize = 12.sp)
                                }
                                Button(
                                    onClick = onModelDownloadClick,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(containerColor = accent)
                                ) {
                                    Text(if (modelDownloading) "Пауза" else if (modelDownloaded > 0L) "Продолжить загрузку" else "Загрузить модель")
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = chatListState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(messages) { _, message ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start
                        ) {
                            Surface(
                                color = if (message.fromUser) Color(0xFF252020) else Color(0xFF151515),
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier.widthIn(max = 300.dp)
                            ) {
                                Text(
                                    message.text,
                                    color = Color.White,
                                    modifier = Modifier.padding(14.dp),
                                    fontSize = 15.sp
                                )
                            }
                        }
                    }
                    if (isGenerating) {
                        item(key = "vectorai_thinking_indicator") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 10.dp, top = 2.dp, bottom = 4.dp),
                                horizontalArrangement = Arrangement.Start
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                AnimatedResponseIndicator(accent = accent)
                                Text(
                                    generationStatus.ifBlank { "Подождите…" },
                                    color = Color(0xFFAAAAAA),
                                    fontSize = 12.sp
                                )
                            }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start
            ) {
                if (showGlobeTip) {
                    Surface(
                        color = Color(0xFF202020),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.padding(end = 9.dp)
                    ) {
                        Text(
                            "Расширенный анализ и более подробные ответы",
                            color = Color.White,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)
                        )
                    }
                }
                IconButton(
                    onClick = { onDeepThinkingChange(!deepThinking) },
                    modifier = Modifier.size(36.dp).background(
                        if (deepThinking) Red.copy(alpha = 0.22f) else Color(0xFF202020),
                        CircleShape
                    )
                ) {
                    Icon(
                        Icons.Default.Public,
                        contentDescription = if (deepThinking) "Расширенный анализ включён" else "Включить расширенный анализ",
                        tint = if (deepThinking) Red else Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 14.dp)
                    .imePadding()
                    .background(Color(0xFF171717), RoundedCornerShape(26.dp))
                    .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 15.sp),
                    decorationBox = { inner ->
                        if (draft.isEmpty()) Text("Сообщение...", color = Color.Gray, fontSize = 15.sp)
                        inner()
                    }
                )
                IconButton(
                    onClick = onSend,
                    enabled = draft.isNotBlank() && modelReady && !isGenerating,
                    modifier = Modifier.size(44.dp).background(accent, CircleShape)
                ) {
                    Icon(Icons.Default.Send, contentDescription = "Отправить", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun AnimatedResponseIndicator(accent: Color) {
    val transition = rememberInfiniteTransition(label = "response_indicator")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2f).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "response_phase"
    )

    Canvas(modifier = Modifier.size(width = 66.dp, height = 28.dp)) {
        val centerY = size.height / 2f
        val centerX = size.width / 2f
        for (index in 0 until 3) {
            val angle = phase + index * (Math.PI.toFloat() * 2f / 3f)
            val pulse = (kotlin.math.sin(angle) + 1f) / 2f
            val radius = 3.2f + pulse * 1.8f
            val x = centerX + kotlin.math.cos(angle) * (13f + pulse * 2f)
            val y = centerY + kotlin.math.sin(angle) * 4f
            drawCircle(
                color = if (index == 0) accent.copy(alpha = 0.55f + pulse * 0.45f)
                else Color.White.copy(alpha = 0.35f + pulse * 0.55f),
                radius = radius,
                center = androidx.compose.ui.geometry.Offset(x, y)
            )
        }
        drawCircle(
            color = accent.copy(alpha = 0.18f),
            radius = 10f + kotlin.math.sin(phase) * 1.5f,
            center = androidx.compose.ui.geometry.Offset(centerX, centerY),
            style = Stroke(width = 1.1f)
        )
    }
}

@Composable
private fun AnimatedGeometryBackground() {
    val transition = rememberInfiniteTransition(label = "geometry")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2.0).toFloat(),
        animationSpec = infiniteRepeatable(animation = tween(18000, easing = LinearEasing), repeatMode = RepeatMode.Restart),
        label = "phase"
    )

    Canvas(modifier = Modifier.fillMaxSize().alpha(0.92f)) {
        val w = size.width
        val h = size.height
        for (i in 0 until 54) {
            val baseX = ((i * 79) % 101) / 100f * w
            val baseY = ((i * 137) % 103) / 103f * h
            val drift = kotlin.math.sin(phase + i * 0.53f)
            val x = baseX + drift * 23f
            val y = baseY + kotlin.math.cos(phase * 0.7f + i) * 17f
            val length = 22f + ((i * 17) % 48)
            val angle = kotlin.math.sin(phase * 0.6f + i * 0.41f) * 0.8f
            val endX = x + kotlin.math.sin(angle) * length
            val endY = y + kotlin.math.cos(angle) * length
            val color = if (i % 3 == 0 || i % 3 == 1) Red.copy(alpha = 0.17f) else Color.White.copy(alpha = 0.13f)
            drawLine(color = color, start = androidx.compose.ui.geometry.Offset(x, y), end = androidx.compose.ui.geometry.Offset(endX, endY), strokeWidth = if (i % 5 == 0) 2.1f else 1.25f)
            if (i % 4 == 0) {
                drawCircle(color = color.copy(alpha = 0.8f), radius = 2.2f + (i % 3), center = androidx.compose.ui.geometry.Offset(endX, endY))
            }
            if (i % 9 == 0) {
                val radius = 12f + (i % 4) * 4f
                drawCircle(color = Red.copy(alpha = 0.075f), radius = radius, center = androidx.compose.ui.geometry.Offset(x + 15f, y - 10f), style = Stroke(width = 1.2f))
            }
        }

        // A few slowly morphing angular outlines give the background a geometric rhythm.
        for (i in 0 until 5) {
            val cx = w * (0.15f + i * 0.18f) + kotlin.math.sin(phase + i) * 12f
            val cy = h * (0.22f + (i % 3) * 0.25f) + kotlin.math.cos(phase + i * 0.7f) * 15f
            val r = 18f + i * 5f
            val path = Path().apply {
                moveTo(cx, cy - r)
                lineTo(cx + r, cy)
                lineTo(cx, cy + r)
                lineTo(cx - r, cy)
                close()
            }
            drawPath(path, color = if (i % 2 == 0) Red.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.07f), style = Stroke(width = 1.1f))
        }
    }
}

@Composable
private fun SettingsScreen(
    modifier: Modifier,
    selectedAccent: String,
    onAccentSelected: (String) -> Unit
) {
    Column(modifier = modifier.fillMaxSize().padding(20.dp)) {
        Text("Внешний вид", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Text("Акцентный цвет", color = Color(0xFFAAAAAA), fontSize = 14.sp)
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            AccentOptions.forEach { option ->
                Surface(
                    onClick = { onAccentSelected(option) },
                    color = Color.Transparent,
                    shape = CircleShape,
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(4.dp).background(parseAccent(option), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (option == selectedAccent) Text("✓", color = Color.White, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}
