package com.example.assistant

import android.Manifest
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

class SettingsActivity : ComponentActivity() {

    private val projLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val d = r.data
            if (r.resultCode == RESULT_OK && d != null) {
                OverlayService.projectionResultCode = r.resultCode
                OverlayService.projectionData = d
                Toast.makeText(this, "Захват экрана разрешён. Теперь (пере)запусти ассистента.", Toast.LENGTH_LONG).show()
            }
        }

    private val micLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Screen() } }
    }

    @Composable
    private fun Field(label: String, key: String, def: String = "", secret: Boolean = false) {
        var v by remember { mutableStateOf(Prefs.get(this@SettingsActivity, key, def)) }
        OutlinedTextField(
            value = v,
            onValueChange = { v = it; Prefs.put(this@SettingsActivity, key, it) },
            label = { Text(label) },
            singleLine = true,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth()
        )
    }

    @Composable
    private fun Toggle(label: String, key: String, def: Boolean) {
        var v by remember { mutableStateOf(Prefs.getBool(this@SettingsActivity, key, def)) }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, Modifier.weight(1f))
            Switch(checked = v, onCheckedChange = { v = it; Prefs.putBool(this@SettingsActivity, key, it) })
        }
    }

    @Composable
    private fun Choice(title: String, key: String, def: String, options: List<Pair<String, String>>) {
        var cur by remember { mutableStateOf(Prefs.get(this@SettingsActivity, key, def)) }
        Text(title)
        options.forEach { (value, label) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = cur == value, onClick = { cur = value; Prefs.put(this@SettingsActivity, key, value) })
                Text(label)
            }
        }
    }

    @Composable
    private fun Screen() {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Cloudflare Workers AI", style = MaterialTheme.typography.titleMedium)
            Field("Cloudflare Account ID", Prefs.CF_ACCOUNT_ID)
            Field("Cloudflare API Token", Prefs.CF_TOKEN, secret = true)
            OutlinedButton(onClick = {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Prefs.CF_DASHBOARD_URL)))
            }, modifier = Modifier.fillMaxWidth()) { Text("Открыть панель Cloudflare (токены)") }
            Text("Модели Workers AI (названия @cf/...)")
            Field("Вкладка «Обычный»", Prefs.MODEL_0, Prefs.DEF_MODEL_0)
            Field("Вкладка «Квен»", Prefs.MODEL_1, Prefs.DEF_MODEL_1)
            Field("Вкладка «Инкогнито»", Prefs.MODEL_2, Prefs.DEF_MODEL_2)
            Field("Vision-модель (анализ экрана)", Prefs.VISION_MODEL, Prefs.DEF_VISION_MODEL)

            Text("Поведение", style = MaterialTheme.typography.titleMedium)
            Toggle("Авто-клик без подтверждения", Prefs.AUTO_CLICK, false)
            Toggle("Озвучивать ответы", Prefs.TTS, true)
            Toggle("Всегда спрашивать куда озвучить (если подключены наушники)", Prefs.ASK_SOUND, true)
            Toggle("Голосовая активация по слову «Квен» (включена при запуске)", Prefs.WAKE, true)
            Text("Ту же активацию включает и выключает круглая кнопка 🎤 в правом верхнем углу оверлея. Изменение вступает в силу при следующем запуске ассистента.")
            Choice(
                "Звук ответов (то же, что кнопки 🎧1 / 🔊2)", Prefs.AUDIO_MODE, AudioRouter.AUTO,
                listOf(
                    AudioRouter.AUTO to "Авто: наушники, если подключены, иначе динамик",
                    AudioRouter.HEAD to "1 — только наушники",
                    AudioRouter.SPEAKER to "2 — только динамик",
                    AudioRouter.MUTE to "Без звука"
                )
            )
            Choice(
                "Кнопка наушников (одиночное нажатие)", Prefs.MEDIA_ACTION, "overlay",
                listOf("overlay" to "Показать/скрыть оверлей", "voice" to "Голосовой запрос")
            )
            Choice(
                "Голос с наушников отправлять во вкладку", Prefs.VOICE_TAB, "1",
                listOf("0" to "Обычный", "1" to "Квен", "2" to "🔒 Инкогнито")
            )

            Text("Запрещённые приложения", style = MaterialTheme.typography.titleMedium)
            Text("В отмеченных приложениях ассистент не делает скриншоты и не кликает.")
            OutlinedButton(onClick = {
                startActivity(Intent(this@SettingsActivity, BlacklistActivity::class.java))
            }, modifier = Modifier.fillMaxWidth()) { Text("Выбрать запрещённые приложения") }

            Text("Запуск оверлея", style = MaterialTheme.typography.titleMedium)
            Text("Порядок важен: сначала разрешения (особенно микрофон, шаг 4), потом «Запустить ассистента».")
            OutlinedButton(onClick = {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }, modifier = Modifier.fillMaxWidth()) { Text("1. Разрешить поверх окон") }
            OutlinedButton(onClick = {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }, modifier = Modifier.fillMaxWidth()) { Text("2. Включить службу доступности (клики)") }
            OutlinedButton(onClick = {
                projLauncher.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
            }, modifier = Modifier.fillMaxWidth()) { Text("3. Разрешить захват экрана") }
            OutlinedButton(onClick = {
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }, modifier = Modifier.fillMaxWidth()) { Text("4. Разрешить микрофон") }
            Button(onClick = {
                if (!Settings.canDrawOverlays(this@SettingsActivity)) {
                    Toast.makeText(this@SettingsActivity, "Сначала шаг 1", Toast.LENGTH_SHORT).show()
                } else {
                    ContextCompat.startForegroundService(this@SettingsActivity, Intent(this@SettingsActivity, OverlayService::class.java))
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("Запустить ассистента (оверлей)") }
            OutlinedButton(onClick = {
                stopService(Intent(this@SettingsActivity, OverlayService::class.java))
            }, modifier = Modifier.fillMaxWidth()) { Text("Остановить ассистента") }
        }
    }
}
