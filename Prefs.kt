package com.example.assistant

import android.content.Context

object Prefs {
    const val CF_ACCOUNT_ID = "cf_account_id"
    const val CF_TOKEN = "cf_token"
    const val MODEL_0 = "cf_model_0"   // вкладка «Обычный»
    const val MODEL_1 = "cf_model_1"   // вкладка «Квен»
    const val MODEL_2 = "cf_model_2"   // вкладка «Инкогнито»
    const val VISION_MODEL = "cf_vision_model"
    const val AUTO_CLICK = "auto_click"
    const val TTS = "tts"
    const val MEDIA_ACTION = "media_action" // "overlay" или "voice"
    const val VOICE_TAB = "voice_tab"       // вкладка для голоса с наушников: 0, 1 или 2
    const val BLACKLIST = "blacklist"       // набор package name запрещённых приложений
    const val AUDIO_MODE = "audio_mode"     // "auto" | "headphones" | "speaker" | "mute"
    const val ASK_SOUND = "ask_sound"       // спрашивать «Куда озвучить ответ?» (если подключены наушники)
    const val WAKE = "wake"                 // голосовая активация «Квен»: вкл/выкл (сохраняется)

    const val DEF_MODEL_0 = "@cf/meta/llama-3.3-70b-instruct-fp8-fast"
    const val DEF_MODEL_1 = "@cf/qwen/qwen3-32b"
    const val DEF_MODEL_2 = "@cf/qwen/qwen3-32b"
    const val DEF_VISION_MODEL = "@cf/meta/llama-3.2-11b-vision-instruct"

    const val CF_DASHBOARD_URL = "https://dash.cloudflare.com/profile/api-tokens"

    const val BLACKLIST_MSG = "Я не могу управлять этим приложением, оно в чёрном списке"

    private fun p(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun get(c: Context, k: String, d: String = ""): String = p(c).getString(k, d) ?: d
    fun put(c: Context, k: String, v: String) = p(c).edit().putString(k, v).apply()
    fun getBool(c: Context, k: String, d: Boolean = false): Boolean = p(c).getBoolean(k, d)
    fun putBool(c: Context, k: String, v: Boolean) = p(c).edit().putBoolean(k, v).apply()
    fun getSet(c: Context, k: String): Set<String> = (p(c).getStringSet(k, emptySet()) ?: emptySet()).toSet()
    fun putSet(c: Context, k: String, v: Set<String>) = p(c).edit().putStringSet(k, v.toSet()).apply()
}
