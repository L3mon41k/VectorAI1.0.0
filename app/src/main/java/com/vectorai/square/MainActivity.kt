package com.vectorai.square

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val android.content.Context.dataStore by preferencesDataStore(name = "vectorai_settings")
private val USER_NAME = stringPreferencesKey("user_name")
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
    val userName by context.dataStore.data.map { it[USER_NAME] ?: "" }
        .collectAsState(initial = "")
    val accentHex by context.dataStore.data.map { it[ACCENT] ?: AccentOptions[0] }
        .collectAsState(initial = AccentOptions[0])
    val accent = parseAccent(accentHex)

    var nameInput by remember(userName) { mutableStateOf(userName) }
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
                        Button(
                            onClick = {
                                selectedPage = "gallery"
                                scope.launch { drawerState.close() }
                            },
                            modifier = Modifier.fillMaxWidth().padding(14.dp).height(52.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF242424),
                                contentColor = Color.White
                            )
                        ) {
                            Text("Галерея", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            ) {
                Scaffold(
                    containerColor = Color(0xFF050505),
                    topBar = {
                        TopAppBar(
                            title = {
                                Text(
                                    when (selectedPage) {
                                        "settings" -> "Настройки"
                                        "gallery" -> "Галерея"
                                        else -> "VectorAI"
                                    },
                                    fontWeight = FontWeight.SemiBold
                                )
                            },
                            navigationIcon = {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(Icons.Default.Menu, contentDescription = "Открыть меню")
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color(0xFF050505),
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
                        "gallery" -> EmptyPage(
                            modifier = Modifier.padding(padding),
                            title = "Галерея пока пуста",
                            subtitle = "Здесь будут отображаться сохранённые материалы."
                        )
                        else -> ChatScreen(
                            modifier = Modifier.padding(padding),
                            userName = userName,
                            messages = messages,
                            draft = draft,
                            onDraftChange = { draft = it },
                            onSend = {
                                val text = draft.trim()
                                if (text.isNotEmpty()) {
                                    messages.add(ChatMessage(text, true))
                                    messages.add(
                                        ChatMessage(
                                            "Локальный ИИ-движок ещё не подключён. Сейчас подготовлена базовая версия приложения.",
                                            false
                                        )
                                    )
                                    draft = ""
                                }
                            },
                            accent = accent
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingScreen(
    value: String,
    onValueChange: (String) -> Unit,
    accent: Color,
    onContinue: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF050505)).padding(26.dp),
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
    accent: Color
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // Decorative motion is restricted to the upper quarter of the chat area.
        AnimatedStickBackground(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(maxHeight * 0.25f)
        )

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
                }
            } else {
                LazyColumn(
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
                    enabled = draft.isNotBlank(),
                    modifier = Modifier.size(44.dp).background(accent, CircleShape)
                ) {
                    Icon(Icons.Default.Send, contentDescription = "Отправить", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun AnimatedStickBackground(modifier: Modifier = Modifier) {
    val motion = rememberInfiniteTransition(label = "stick_motion")
    val angleA by motion.animateFloat(
        initialValue = -32f,
        targetValue = 328f,
        animationSpec = infiniteRepeatable(tween(7200), repeatMode = RepeatMode.Restart),
        label = "stick_a"
    )
    val angleB by motion.animateFloat(
        initialValue = 48f,
        targetValue = 408f,
        animationSpec = infiniteRepeatable(tween(9100), repeatMode = RepeatMode.Restart),
        label = "stick_b"
    )
    val angleC by motion.animateFloat(
        initialValue = 110f,
        targetValue = 470f,
        animationSpec = infiniteRepeatable(tween(6400), repeatMode = RepeatMode.Restart),
        label = "stick_c"
    )
    val angleD by motion.animateFloat(
        initialValue = 5f,
        targetValue = 365f,
        animationSpec = infiniteRepeatable(tween(10400), repeatMode = RepeatMode.Restart),
        label = "stick_d"
    )

    Canvas(modifier = modifier) {
        val stickWidth = 7.dp.toPx()
        val stickHeight = 43.dp.toPx()
        val positions = listOf(
            Offset(size.width * 0.18f, size.height * 0.28f),
            Offset(size.width * 0.39f, size.height * 0.66f),
            Offset(size.width * 0.68f, size.height * 0.24f),
            Offset(size.width * 0.86f, size.height * 0.68f)
        )
        val angles = listOf(angleA, angleB, angleC, angleD)

        positions.forEachIndexed { index, center ->
            rotate(degrees = angles[index], pivot = center) {
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.27f),
                    topLeft = Offset(center.x - stickWidth / 2f, center.y - stickHeight / 2f),
                    size = Size(stickWidth, stickHeight),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(stickWidth / 2f)
                )
            }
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

@Composable
private fun EmptyPage(modifier: Modifier, title: String, subtitle: String) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(subtitle, color = Color(0xFF999999), fontSize = 14.sp)
    }
}
