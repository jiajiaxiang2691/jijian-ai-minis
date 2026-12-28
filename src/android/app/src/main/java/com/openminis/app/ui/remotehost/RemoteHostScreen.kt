package com.openminis.app.ui.remotehost

// 远程主机（dsh 直连）第一版。协议参考 QuayBot（github.com/kdczyz/dsh-quaybot，MIT）：
// launch token 经 GET /?token= 兑换 dsh-auth-* cookie；RPC 走 POST /api/<endpoint>；
// 流式走 WS /api/remote.mux（open/item/end/cancel 帧，首开 $events 收 ready）；
// 虚拟屏 WS /ws/screens/{bot}/stream?bin=1&fmt=webp，DSH1 增量瓦片。

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Rect
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

private class RemoteHostClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(false).pingInterval(15, TimeUnit.SECONDS).build()
    var base: String = ""
    var cookie: String = ""
    private var mux: WebSocket? = null
    private var screenWs: WebSocket? = null
    var onLog: (String) -> Unit = {}
    var onReply: (String) -> Unit = {}
    var onScreen: (Bitmap) -> Unit = {}
    var onState: (String) -> Unit = {}
    private var sessionId: String = ""
    private var canvasBmp: Bitmap? = null

    /**
     * Bumped on every connect/disconnect. WebSocket callbacks capture the
     * generation they belong to and drop their events once it moves on, so
     * a socket from the previous host cannot write state for the new one.
     */
    @Volatile private var generation: Int = 0

    private fun wsBase() = base.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")

    suspend fun connect(rawUrl: String, token: String, password: String): Boolean = withContext(Dispatchers.IO) {
        // Switching hosts (or reconnecting): cancel the old sockets and
        // drop everything that belonged to the old host before starting.
        generation++
        mux?.cancel(); screenWs?.cancel()
        mux = null; screenWs = null
        sessionId = ""
        canvasBmp = null
        var url = rawUrl.trim().trimEnd('/')
        var tok = token.trim()
        if (url.contains("token=")) {
            tok = url.substringAfter("token=").substringBefore("&").substringBefore("#")
            url = url.substringBefore("?").trimEnd('/')
        }
        if (!url.startsWith("http")) url = "http://$url"
        base = url
        onState("连接中…")
        cookie = ""
        if (password.isNotBlank()) {
            val body = JSONObject().put("password", password).toString()
                .let { it.toRequestBody("application/json".toMediaType()) }
            runCatching {
                http.newCall(Request.Builder().url("$base/__dsh/connect").post(body).build())
                    .execute().use { resp -> harvest(resp) }
            }
        }
        if (cookie.isEmpty() && tok.isNotBlank()) {
            val enc = URLEncoder.encode(tok, "UTF-8")
            runCatching {
                http.newCall(Request.Builder().url("$base/?token=$enc").build())
                    .execute().use { resp -> harvest(resp) }
            }
        }
        if (cookie.isEmpty()) { onState("凭证兑换失败：没拿到 dsh-auth cookie"); return@withContext false }
        openMux()
        true
    }

    private fun harvest(resp: Response) {
        for (h in resp.headers("Set-Cookie")) {
            if (h.startsWith("dsh-auth-")) cookie = h.substringBefore(";")
        }
    }

    private fun openMux() {
        val gen = generation
        val req = Request.Builder().url(wsBase() + "/api/remote.mux")
            .header("Cookie", cookie).build()
        mux = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                if (gen != generation) return
                val id = UUID.randomUUID().toString()
                ws.send(JSONObject().put("type", "open").put("streamId", id)
                    .put("endpoint", "\$events")
                    .put("payload", JSONObject().put("args", JSONObject())).toString())
                onState("已连接（等待 ready）")
            }
            override fun onMessage(ws: WebSocket, text: String) {
                if (gen != generation) return
                onLog(text.take(500))
                val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
                val value = obj.optJSONObject("value") ?: return
                if (value.optString("type") == "ready") onState("已连接")
                extractText(value)?.let { if (it.isNotBlank()) onReply(it) }
            }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (gen != generation) return
                onState("连接断开：${t.message ?: "未知错误"}")
            }
            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (gen != generation) return
                onState("已断开")
            }
        })
    }

    private fun extractText(o: JSONObject): String? {
        val sb = StringBuilder()
        fun walk(v: Any?) {
            when (v) {
                is JSONObject -> {
                    if (v.optString("type") == "text" && v.has("text")) sb.append(v.optString("text"))
                    else if (v.has("delta") && v.opt("delta") is String) sb.append(v.optString("delta"))
                    else v.keys().forEach { k -> if (k != "type") walk(v.opt(k)) }
                }
                is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i))
            }
        }
        walk(o)
        return if (sb.isEmpty()) null else sb.toString()
    }

    private suspend fun rpc(endpoint: String, args: JSONObject): JSONObject? = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("type", "client-request")
            .put("rpcId", UUID.randomUUID().toString()).put("method", endpoint)
            .put("payload", JSONObject().put("args", args))
        val body = payload.toString().toRequestBody("application/json".toMediaType())
        runCatching {
            http.newCall(Request.Builder().url("$base/api/$endpoint").post(body)
                .header("Cookie", cookie).build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                onLog(text.take(500))
                JSONObject(text).optJSONObject("result")?.optJSONObject("value")
            }
        }.getOrNull()
    }

    suspend fun sendMessage(text: String) {
        if (sessionId.isEmpty()) {
            val v = rpc("session/create", JSONObject().put("request", JSONObject()))
            sessionId = v?.optString("sessionId").orEmpty()
            if (sessionId.isEmpty()) { onState("创建会话失败，看原始帧日志"); return }
            openFollow()
        }
        val args = JSONObject().put("request", JSONObject()
            .put("requestId", UUID.randomUUID().toString())
            .put("sessionId", sessionId).put("mode", "queue")
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text))))
        rpc("session/prompt", args)
    }

    private fun openFollow() {
        val ws = mux ?: return
        val args = JSONObject().put("request", JSONObject()
            .put("address", JSONObject().put("kind", "session").put("sessionId", sessionId))
            .put("assistantStream", true).put("maxMessages", 120))
        ws.send(JSONObject().put("type", "open").put("streamId", UUID.randomUUID().toString())
            .put("endpoint", "session/follow")
            .put("payload", JSONObject().put("args", args)).toString())
    }

    fun openScreen(bot: String) {
        val gen = generation
        screenWs?.cancel()
        val req = Request.Builder()
            .url(wsBase() + "/ws/screens/" + URLEncoder.encode(bot, "UTF-8") + "/stream?bin=1&fmt=webp")
            .header("Cookie", cookie).build()
        screenWs = http.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                if (gen != generation) return
                decodeDsh1(bytes.toByteArray())
            }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (gen != generation) return
                onLog("虚拟屏连接失败：${t.message}")
            }
        })
    }

    private fun decodeDsh1(data: ByteArray) {
        if (data.size < 8) return
        val magic = String(data, 0, 4, Charsets.US_ASCII)
        if (magic == "DSHK") return
        if (magic != "DSH1") return
        val headerLen = (data[4].toInt() and 0xFF) or ((data[5].toInt() and 0xFF) shl 8) or
            ((data[6].toInt() and 0xFF) shl 16) or ((data[7].toInt() and 0xFF) shl 24)
        if (headerLen <= 0 || 8L + headerLen.toLong() > data.size.toLong()) return
        val header = runCatching {
            JSONObject(String(data, 8, headerLen, Charsets.UTF_8))
        }.getOrNull() ?: return
        val w = header.optInt("w"); val h = header.optInt("h")
        if (w <= 0 || h <= 0 || w > 8192 || h > 8192) return
        var bmp = canvasBmp
        if (bmp == null || bmp.width != w || bmp.height != h || header.optBoolean("full")) {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            canvasBmp = bmp
        }
        val canvas = AndroidCanvas(bmp)
        val payloadStart = 8 + headerLen
        val tiles = header.optJSONArray("tiles") ?: JSONArray()
        for (i in 0 until tiles.length()) {
            val t = tiles.optJSONObject(i) ?: continue
            val o = t.optInt("o"); val l = t.optInt("l")
            val tx = t.optInt("x"); val ty = t.optInt("y")
            val tw = t.optInt("w"); val th = t.optInt("h")
            // Negative offset/length or a tile hanging off the canvas is a
            // malformed frame: skip it. Bounds in Long so a crafted
            // o/l near Int.MAX_VALUE cannot overflow past the check.
            if (o < 0 || l <= 0) continue
            if (payloadStart.toLong() + o.toLong() + l.toLong() > data.size.toLong()) continue
            if (tx < 0 || ty < 0 || tw <= 0 || th <= 0) continue
            if (tx.toLong() + tw.toLong() > w.toLong() || ty.toLong() + th.toLong() > h.toLong()) continue
            val tile = BitmapFactory.decodeByteArray(data, payloadStart + o, l) ?: continue
            canvas.drawBitmap(tile, null, Rect(tx, ty, tx + tw, ty + th), null)
        }
        onScreen(bmp.copy(Bitmap.Config.ARGB_8888, false))
    }

    fun disconnect() {
        generation++
        mux?.cancel(); screenWs?.cancel()
        mux = null; screenWs = null; sessionId = ""
        canvasBmp = null
        onState("已断开")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteHostScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("remote_host", Context.MODE_PRIVATE) }
    var url by remember { mutableStateOf(prefs.getString("url", "") ?: "") }
    var token by remember { mutableStateOf(prefs.getString("token", "") ?: "") }
    var password by remember { mutableStateOf(prefs.getString("password", "") ?: "") }
    var bot by remember { mutableStateOf(prefs.getString("bot", "a") ?: "a") }
    var status by remember { mutableStateOf("未连接") }
    var input by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var screen by remember { mutableStateOf<Bitmap?>(null) }
    val logs = remember { mutableStateListOf<String>() }
    val client = remember { RemoteHostClient() }
    val scope = rememberCoroutineScope()
    // Client callbacks fire on OkHttp/IO threads; Compose snapshot state is
    // only mutated on the main thread.
    client.onState = { v -> scope.launch(Dispatchers.Main) { status = v } }
    client.onLog = { v ->
        scope.launch(Dispatchers.Main) {
            logs.add(0, v); if (logs.size > 50) logs.removeAt(logs.lastIndex)
        }
    }
    client.onReply = { v -> scope.launch(Dispatchers.Main) { reply += v } }
    client.onScreen = { v -> scope.launch(Dispatchers.Main) { screen = v } }
    // Leaving the page tears both WebSockets down instead of leaking them
    // (and their callbacks into a dead composition).
    DisposableEffect(client) {
        onDispose { client.disconnect() }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("远程主机") }, navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
        })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text("连接电脑上的 dsh（直连模式）。填主机地址和 launch token，或连接密码。", style = MaterialTheme.typography.bodyMedium) }
            item { OutlinedTextField(url, { url = it }, label = { Text("主机地址，如 http://192.168.1.10:3080") }, modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(token, { token = it }, label = { Text("launch token") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(password, { password = it }, label = { Text("连接密码（与 token 二选一）") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = {
                        prefs.edit().putString("url", url).putString("token", token)
                            .putString("password", password).putString("bot", bot).apply()
                        scope.launch { client.connect(url, token, password) }
                    }) { Text("连接") }
                    OutlinedButton(onClick = { client.disconnect() }) { Text("断开") }
                }
            }
            item { Text("状态：$status", style = MaterialTheme.typography.bodyMedium) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(bot, { bot = it }, label = { Text("虚拟屏 BOT 名") }, modifier = Modifier.weight(1f))
                    Button(onClick = { client.openScreen(bot.ifBlank { "a" }) }) { Text("看虚拟屏") }
                }
            }
            screen?.let { bmp ->
                item { Image(bmp.asImageBitmap(), contentDescription = "虚拟屏", modifier = Modifier.fillMaxWidth()) }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(input, { input = it }, label = { Text("发给远程 dsh 的消息") }, modifier = Modifier.weight(1f))
                    Button(onClick = {
                        val t = input; input = ""; reply = ""
                        scope.launch { client.sendMessage(t) }
                    }) { Text("发送") }
                }
            }
            if (reply.isNotEmpty()) item { Text(reply, style = MaterialTheme.typography.bodyMedium) }
            item { Text("原始帧日志", style = MaterialTheme.typography.titleSmall) }
            items(logs) { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
