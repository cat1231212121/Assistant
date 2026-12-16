package com.example.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Состояние запроса одной вкладки. */
class ChatState {
    var busy by mutableStateOf(false)
    var streaming by mutableStateOf("")
    var error by mutableStateOf("")
    var job: Job? = null
}

class MainActivity : ComponentActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val states = List(3) { ChatState() }
    private var tick by mutableStateOf(0)
    private var audioTick by mutableStateOf(0)
    private var voice: VoiceInput? = null

    private val micLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scope.launch { HistoryStore.load(this@MainActivity) }
        for (t in 0..2) HistoryStore.ensure(t)
        setContent { MaterialTheme { App() } }
    }

    override fun onResume() {
        super.onResume()
        tick++
    }

    override fun onDestroy() {
        scope.cancel()
        voice?.destroy()
        Speaker.stop()
        SoundChooser.dismiss()
        if (isFinishing) HistoryStore.clearIncognito()
        super.onDestroy()
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))

    private fun openKeyPage() =
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Prefs.CF_DASHBOARD_URL)))

    private fun sendFrom(tab: Int, text: String) {
        val st = states[tab]
        if (text.isBlank() || st.busy) return
        Speaker.stop()
        SoundChooser.dismiss()
        st.busy = true
        st.error = ""
        st.streaming = ""
        st.job = scope.launch {
            try {
                val ans = ChatEngine.send(this@MainActivity, tab, text, { st.streaming = it })
                SoundChooser.handleAnswer(this@MainActivity, ans, false)
            } catch (e: CancellationException) {
                st.error = "⏹ Остановлено"
                throw e
            } catch (e: Exception) {
                st.error = ChatEngine.errorText(this@MainActivity, e)
            } finally {
                st.busy = false
                st.streaming = ""
            }
        }
    }

    private fun stopTab(tab: Int) {
        states[tab].job?.cancel()
        Speaker.stop()
        SoundChooser.dismiss()
        voice?.cancel()
    }

    private fun startVoice(onText: (String) -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        Speaker.stop()
        if (voice == null) voice = VoiceInput(this)
        voice?.start({ t ->
            val cmd = AudioRouter.parseCommand(t)
            if (cmd != null) {
                AudioRouter.set(this, cmd, true)
                audioTick++
                Toast.makeText(this, "Звук: ${AudioRouter.label(cmd)}", Toast.LENGTH_SHORT).show()
            } else onText(t)
        }) { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
    }

    @Composable
    private fun App() {
        var tab by remember { mutableStateOf(0) }
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    when (tab) {
                        2 -> "🔒 Инкогнито"
                        1 -> "Q  Квен"
                        else -> "Обычный"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = if (tab == 2) Color.Red else Color.Unspecified
                )
                OutlinedButton(onClick = { openSettings() }) { Text("⚙ Настройки") }
            }
            TabRow(selectedTabIndex = tab) {
                listOf("Обычный", "Q Квен", "🔒 Инкогнито").forEachIndexed { i, title ->
                    Tab(selected = tab == i, onClick = {
                        if (tab == 2 && i != 2) {
                            states[2].job?.cancel()
                            HistoryStore.clearIncognito()
                        }
                        if (i == 2) HistoryStore.ensure(2)
                        tab = i
                    }, text = { Text(title) })
                }
            }
            ChatScreen(tab)
        }
    }

    @Composable
    private fun AudioButtons() {
        var m by remember(audioTick) { mutableStateOf(AudioRouter.mode(this@MainActivity)) }
        val on = Color(0xFFC8E6C9)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Звук: ${AudioRouter.label(m)}")
            OutlinedButton(
                onClick = { m = AudioRouter.toggle(this@MainActivity, AudioRouter.HEAD) },
                colors = ButtonDefaults.outlinedButtonColors(containerColor = if (m == AudioRouter.HEAD) on else Color.Unspecified)
            ) { Text("🎧 1") }
            OutlinedButton(
                onClick = { m = AudioRouter.toggle(this@MainActivity, AudioRouter.SPEAKER) },
                colors = ButtonDefaults.outlinedButtonColors(containerColor = if (m == AudioRouter.SPEAKER) on else Color.Unspecified)
            ) { Text("🔊 2") }
        }
    }

    @Composable
    private fun ChatScreen(tab: Int) {
        val st = states[tab]
        val keyOk = remember(tick, tab) { ChatEngine.hasKey(this@MainActivity) }

        if (!keyOk) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Введи ключ в настройках", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { openSettings() }) { Text("Открыть настройки") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { openKeyPage() }) { Text("Открыть панель Cloudflare (токены)") }
            }
        } else {
            var input by remember(tab) { mutableStateOf("") }
            var history by remember(tab) { mutableStateOf(false) }
            val session = HistoryStore.cur[tab]
            val listState = rememberLazyListState()
            val msgs = session?.messages?.toList() ?: emptyList()
            val count = msgs.size + (if (st.busy) 1 else 0) + (if (st.error.isNotEmpty()) 1 else 0)
            LaunchedEffect(count, st.streaming) {
                if (count > 0) listState.scrollToItem(count - 1)
            }

            Column(Modifier.fillMaxSize()) {
                Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { HistoryStore.newChat(tab); history = false }) { Text("Новый чат") }
                    if (tab != 2) {
                        OutlinedButton(onClick = { history = !history }) { Text(if (history) "К чату" else "История") }
                    }
                    if (tab != 2 && history) {
                        OutlinedButton(onClick = {
                            scope.launch { HistoryStore.clearAll(this@MainActivity) }
                        }) { Text("Очистить") }
                    }
                }
                Row(Modifier.padding(horizontal = 8.dp)) { AudioButtons() }
                if (tab == 2) {
                    Text(
                        "🔒 История только в памяти, пропадёт при выходе из вкладки",
                        color = Color.Red,
                        modifier = Modifier.padding(8.dp)
                    )
                }
                if (history && tab != 2) {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        items(HistoryStore.sessions.filter { it.tab == tab && it.messages.isNotEmpty() }) { s ->
                            Text(
                                s.title,
                                Modifier.fillMaxWidth().clickable { HistoryStore.resume(s); history = false }.padding(12.dp)
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(msgs) { m ->
                            Text((if (m.role == "user") "Ты: " else "ИИ: ") + m.content)
                        }
                        if (st.busy) item { Text("ИИ: " + st.streaming.ifEmpty { "…" }) }
                        if (st.error.isNotEmpty()) item { Text(st.error, color = Color.Red) }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Сообщение") },
                        maxLines = 4
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = {
                            val t = input
                            if (t.isNotBlank() && !st.busy) {
                                input = ""
                                sendFrom(tab, t)
                            }
                        }) { Text("➤") }
                        OutlinedButton(onClick = { startVoice { input = it } }) { Text("🎤") }
                    }
                }
                Button(
                    onClick = { stopTab(tab) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F), contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
                ) { Text("■ СТОП") }
            }
        }
    }
}
