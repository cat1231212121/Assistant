package com.example.assistant

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Общая логика для Activity и оверлея. Вкладки: 0 = Обычный, 1 = Квен, 2 = Инкогнито. */
object ChatEngine {

    /** «Ключ введён» = заполнены оба поля: Cloudflare Account ID и API Token. */
    fun hasKey(ctx: Context): Boolean =
        Prefs.get(ctx, Prefs.CF_ACCOUNT_ID).trim().isNotEmpty() && Prefs.get(ctx, Prefs.CF_TOKEN).trim().isNotEmpty()

    fun modelOf(ctx: Context, tab: Int): String {
        val (k, d) = when (tab) {
            0 -> Prefs.MODEL_0 to Prefs.DEF_MODEL_0
            1 -> Prefs.MODEL_1 to Prefs.DEF_MODEL_1
            else -> Prefs.MODEL_2 to Prefs.DEF_MODEL_2
        }
        return Prefs.get(ctx, k, d).trim().ifEmpty { d }
    }

    fun online(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val n = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(n) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Добавляет сообщение в текущую сессию вкладки, получает ответ (стримом через onText)
     * и сохраняет (Room; вкладка «Инкогнито» — только RAM).
     * Если передан screen — вместо обычного чата работает цикл управления экраном.
     * Вызывать из главного потока (корутина на Dispatchers.Main).
     */
    suspend fun send(
        ctx: Context,
        tab: Int,
        text: String,
        onText: (String) -> Unit,
        screen: (suspend (String) -> String)? = null
    ): String {
        if (!hasKey(ctx)) throw MissingKeyException()
        if (!online(ctx)) throw UnknownHostException("offline")
        val s = HistoryStore.ensure(tab)
        s.messages.add(Msg("user", text))
        HistoryStore.persist(ctx, s)
        val ans = if (screen != null) screen(text)
        else AiRepository(ctx).chat(modelOf(ctx, tab), s.messages.toList(), onText)
        s.messages.add(Msg("assistant", ans))
        HistoryStore.persist(ctx, s)
        return ans
    }

    private fun isNetErr(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.any {
            it is ConnectException || it is SocketTimeoutException || it is UnknownHostException || it is NoRouteToHostException
        }

    fun errorText(ctx: Context, e: Throwable): String = when {
        e is MissingKeyException -> "Введи ключ в настройках."
        e is ApiError && (e.code == 401 || e.code == 403) -> "Проверь Account ID и API Token в настройках (сервер ответил ${e.code})."
        e is ApiError && e.code == 404 -> "Модель или аккаунт не найдены (404). Проверь Account ID и название модели в настройках."
        e is ApiError && e.code == 429 -> "Дневной бесплатный лимит Cloudflare исчерпан или слишком много запросов — подожди и повтори."
        !online(ctx) -> "Нет интернета. Проверь соединение и повтори."
        isNetErr(e) -> "Не удалось связаться с сервером. Проверь интернет."
        else -> "Ошибка: ${e.message}"
    }
}
