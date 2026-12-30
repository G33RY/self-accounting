package hu.gergoimre.selfaccounting.app.telegram

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList

/** A local stand-in for api.telegram.org: records every call and answers getUpdates from a queue. */
class FakeTelegram {
    data class Call(
        val method: String,
        val body: String,
    )

    val calls = CopyOnWriteArrayList<Call>()

    /** While set, sendMessage answers 502 as Telegram does when it is down. */
    @Volatile
    var failSends = false
    private val updates = ConcurrentLinkedQueue<String>()
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    init {
        server.createContext("/") { exchange ->
            val method = exchange.requestURI.path.substringAfterLast('/')
            val body = exchange.requestBody.readAllBytes().decodeToString()
            calls += Call(method, body)
            if (method == "sendMessage" && failSends) {
                val error = """{"ok":false,"error_code":502,"description":"Bad Gateway"}""".toByteArray()
                exchange.sendResponseHeaders(502, error.size.toLong())
                exchange.responseBody.use { it.write(error) }
                return@createContext
            }
            val response =
                when (method) {
                    "getUpdates" -> """{"ok":true,"result":[${updates.poll().orEmpty()}]}"""
                    "sendMessage" -> """{"ok":true,"result":{"message_id":${calls.size}}}"""
                    else -> """{"ok":true,"result":true}"""
                }.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
    }

    val url: String get() = "http://127.0.0.1:${server.address.port}"

    fun queueCallback(
        updateId: Long,
        chatId: Long,
        data: String,
    ) {
        updates +=
            """{"update_id":$updateId,"callback_query":{"id":"cb$updateId","data":"$data",""" +
            """"message":{"message_id":1,"chat":{"id":$chatId}}}}"""
    }

    fun sent(method: String): List<String> = calls.filter { it.method == method }.map { it.body }
}
