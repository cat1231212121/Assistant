package com.example.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiError(val code: Int, msg: String) : IOException(msg)
class MissingKeyException : Exception("Введи Account ID и API Token в настройках")

suspend fun Call.await(): Response = suspendCancellableCoroutine { c ->
    c.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (c.isActive) c.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (c.isActive) c.resume(response) else response.close()
        }
    })
}

object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()
    val JSON = "application/json".toMediaType()

    /** Выполняет запрос вне главного потока, возвращает (код, тело). Отменяется вместе с корутиной. */
    suspend fun exec(req: Request, c: OkHttpClient = client): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            c.newCall(req).await().use { it.code to (it.body?.string() ?: "") }
        }
}

class ToolCall(val id: String, val name: String, val args: JSONObject)

/** Результат одного раунда: текст, запрошенные инструменты и готовое assistant-сообщение для истории. */
class Round(val text: String, val calls: List<ToolCall>, val assistantMsg: JSONObject)

/** Накопитель вызова инструмента из потока. */
private class Blk(var id: String, var name: String) {
    val sb = StringBuilder()
}

/** Единый клиент Cloudflare Workers AI (OpenAI-совместимый /ai/v1/chat/completions). */
class AiRepository(private val ctx: Context) {

    companion object {
        private val toolsOk = HashMap<String, Boolean>()
        private val main = Handler(Looper.getMainLooper())
        private const val BASE_URL =
            "https://api.cloudflare.com/client/v4/accounts/{ACCOUNT_ID}/ai/v1/chat/completions"
    }

    private val system =
        "Ты полезный ассистент. Отвечай по-русски, кратко и по делу. " +
            "Для маршрутов и поиска магазинов используй инструменты."

    /** Колбэк текста всегда вызывается в главном потоке. */
    private fun emit(cb: (String) -> Unit, s: String) {
        main.post { cb(s) }
    }

    private fun errMsg(o: JSONObject): String {
        val list = o.optJSONArray("errors")
        if (list != null && list.length() > 0) return list.optJSONObject(0)?.optString("message", "ошибка") ?: "ошибка"
        return when (val e = o.opt("error")) {
            is JSONObject -> e.optString("message", "ошибка")
            is String -> e
            else -> "ошибка"
        }
    }

    /** Account ID и API Token читаются из SharedPreferences ("cf_account_id", "cf_token"). */
    private fun request(body: JSONObject): Request {
        val account = Prefs.get(ctx, Prefs.CF_ACCOUNT_ID).trim()
        val token = Prefs.get(ctx, Prefs.CF_TOKEN).trim()
        if (account.isEmpty() || token.isEmpty()) throw MissingKeyException()
        return Request.Builder()
            .url(BASE_URL.replace("{ACCOUNT_ID}", account))
            .header("Authorization", "Bearer $token")
            .post(body.toString().toRequestBody(Http.JSON))
            .build()
    }

    // ------------------------------------------------------------------ SSE
    private suspend fun sse(req: Request, onData: (String) -> Unit) = suspendCancellableCoroutine<Unit> { c ->
        val es = EventSources.createFactory(Http.client).newEventSource(req, object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                try {
                    onData(data)
                } catch (e: Exception) {
                    eventSource.cancel()
                    if (c.isActive) c.resumeWithException(e)
                }
            }

            override fun onClosed(eventSource: EventSource) {
                if (c.isActive) c.resume(Unit)
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                if (!c.isActive) return
                if (response != null && !response.isSuccessful) {
                    val b = try {
                        response.body?.string() ?: ""
                    } catch (_: Exception) {
                        ""
                    }
                    c.resumeWithException(ApiError(response.code, "HTTP ${response.code}: ${b.take(200)}"))
                } else {
                    c.resumeWithException(t ?: IOException("Соединение прервано"))
                }
            }
        })
        c.invokeOnCancellation { es.cancel() }
    }

    // ------------------------------------------------------------------ один раунд (streaming)
    private suspend fun round(model: String, msgs: JSONArray, onText: (String) -> Unit, tools: Boolean): Round {
        val body = JSONObject().put("model", model).put("stream", true).put("messages", msgs)
        if (tools) body.put("tools", Tools.schema)
        val req = request(body)

        val text = StringBuilder()
        val calls = TreeMap<Int, Blk>()
        sse(req) { data ->
            if (data.trim() == "[DONE]") return@sse
            val o = JSONObject(data)
            if (o.has("error")) throw ApiError(500, errMsg(o))
            val ch = o.optJSONArray("choices") ?: return@sse
            if (ch.length() == 0) return@sse
            val d = ch.getJSONObject(0).optJSONObject("delta") ?: return@sse
            if (!d.isNull("content")) {
                val t = d.optString("content", "")
                if (t.isNotEmpty()) {
                    text.append(t)
                    emit(onText, text.toString())
                }
            }
            val tc = d.optJSONArray("tool_calls")
            if (tc != null) {
                for (i in 0 until tc.length()) {
                    val x = tc.getJSONObject(i)
                    val b = calls.getOrPut(x.optInt("index", 0)) { Blk("", "") }
                    if (x.has("id") && !x.isNull("id")) b.id = x.getString("id")
                    val fn = x.optJSONObject("function")
                    if (fn != null) {
                        if (fn.has("name") && !fn.isNull("name")) b.name = fn.getString("name")
                        if (fn.has("arguments") && !fn.isNull("arguments")) b.sb.append(fn.getString("arguments"))
                    }
                }
            }
        }

        val callList = calls.values.map {
            val args = try {
                JSONObject(it.sb.toString().ifBlank { "{}" })
            } catch (_: JSONException) {
                JSONObject()
            }
            ToolCall(it.id, it.name, args)
        }
        val am = JSONObject().put("role", "assistant").put("content", text.toString())
        if (callList.isNotEmpty()) {
            val arr = JSONArray()
            for (b in calls.values) {
                arr.put(
                    JSONObject().put("id", b.id).put("type", "function").put(
                        "function",
                        JSONObject().put("name", b.name).put("arguments", b.sb.toString().ifBlank { "{}" })
                    )
                )
            }
            am.put("tool_calls", arr)
        }
        return Round(text.toString(), callList, am)
    }

    /** Если модель не умеет tools — повторяем запрос без них. */
    private suspend fun roundSafe(model: String, msgs: JSONArray, onText: (String) -> Unit): Round {
        val use = toolsOk[model] != false
        return try {
            round(model, msgs, onText, use)
        } catch (e: ApiError) {
            val toolProblem = e.code in listOf(400, 404, 422) && (e.message ?: "").contains("tool", ignoreCase = true)
            if (use && toolProblem) {
                toolsOk[model] = false
                round(model, msgs, onText, false)
            } else throw e
        }
    }

    // ------------------------------------------------------------------ чат с циклом инструментов
    suspend fun chat(model: String, history: List<Msg>, onText: (String) -> Unit): String {
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        history.forEach { msgs.put(JSONObject().put("role", it.role).put("content", it.content)) }

        repeat(5) {
            val r = roundSafe(model, msgs, onText)
            if (r.calls.isEmpty()) return r.text.ifBlank { "(пустой ответ)" }
            msgs.put(r.assistantMsg)
            for (c in r.calls) {
                msgs.put(
                    JSONObject().put("role", "tool").put("tool_call_id", c.id)
                        .put("content", Tools.run(c.name, c.args))
                )
            }
        }
        return "Слишком много шагов с инструментами."
    }

    // ------------------------------------------------------------------ управление экраном (Vision, без стриминга)
    suspend fun visionStep(task: String, done: List<String>, shot: Shot): JSONObject {
        val model = Prefs.get(ctx, Prefs.VISION_MODEL, Prefs.DEF_VISION_MODEL).ifBlank { Prefs.DEF_VISION_MODEL }
        val prompt = "Ты управляешь Android-телефоном. Задача пользователя: $task\n" +
            "Уже сделано: ${if (done.isEmpty()) "ничего" else done.joinToString("; ")}\n" +
            "Скриншот имеет размер ${shot.w}x${shot.h} пикселей, координаты (0,0) — левый верхний угол.\n" +
            "Ответь ТОЛЬКО одним JSON без пояснений:\n" +
            "{\"action\":\"click\",\"x\":<int>,\"y\":<int>,\"reason\":\"что нажимаем\"}\n" +
            "или, если задача выполнена либо нужен только текстовый ответ:\n" +
            "{\"action\":\"done\",\"text\":\"ответ пользователю по-русски\"}"
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(
                JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,${shot.b64}"))
            )
        val body = JSONObject().put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        val (code, resp) = Http.exec(request(body))
        if (code !in 200..299) throw ApiError(code, "Cloudflare $code: ${resp.take(200)}")
        val message = JSONObject(resp).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val txt = if (message.isNull("content")) "" else message.optString("content", "")
        val a = txt.indexOf('{')
        val b = txt.lastIndexOf('}')
        if (a < 0 || b < a) return JSONObject().put("action", "done").put("text", txt)
        return try {
            JSONObject(txt.substring(a, b + 1))
        } catch (_: JSONException) {
            JSONObject().put("action", "done").put("text", txt)
        }
    }
}
