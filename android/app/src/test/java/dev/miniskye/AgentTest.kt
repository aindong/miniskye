package dev.miniskye

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

/** Runs the whole loop against a scripted server. */
class AgentTest {
    private val seen = mutableListOf<String>()
    private val requests = mutableListOf<String>()
    private var hearDuringTap: (() -> Unit)? = null
    private var hearDuringLook: (() -> Unit)? = null

    private val phone = object : Phone {
        override val apps = listOf("Clock", "Settings")
        override fun look(): Phone.Screen {
            hearDuringLook?.invoke()
            hearDuringLook = null
            return Phone.Screen("aGk=", 560, 1244, "10,20 OK", false)
        }
        override fun run(command: Command): String? {
            seen += command.name + command.numbers + command.text
            hearDuringTap?.invoke()
            hearDuringTap = null
            return if (command.text == "Nope") "no app called Nope" else null
        }
        override fun ask(question: String) = "Yes"
        override fun show(status: String) { seen += "show $status" }
    }

    /** Each reply is a list of pieces as a model would stream them, or a status code to fail with. */
    private fun run(vararg replies: Any, onAgent: (Agent) -> Unit = {}): String {
        val queue = ArrayDeque(replies.toList())
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/v1/chat/completions") { exchange ->
            requests += exchange.requestBody.bufferedReader().readText()
            val reply = queue.removeFirst()
            if (reply is Int) {
                exchange.sendResponseHeaders(reply, 0)
            } else {
                exchange.sendResponseHeaders(200, 0)
                for (piece in reply as List<*>) {
                    val event = JSONObject().put("choices", listOf(mapOf("delta" to mapOf("content" to piece))))
                    exchange.responseBody.write("data: $event\n\n".toByteArray())
                }
                exchange.responseBody.write("data: [DONE]\n\n".toByteArray())
            }
            exchange.close()
        }
        http.start()
        try {
            return Agent(phone, Server("http://127.0.0.1:${http.address.port}/v1", "k", "m"), "prompt", "task").also(onAgent).run()
        } finally {
            http.stop(0)
        }
    }

    @Test fun runsLinesThatArriveInPieces() {
        assertEquals("All set", run(listOf("I will tap.\nta", "p 1,", "2\ntype hi", " there\nen", "ter"), listOf("done All set")))
        assertEquals(listOf("tap[1, 2]", "type[]hi there", "enter[]"), seen)
    }

    @Test fun firstTurnListsTheApps() {
        run(listOf("open Clock"), listOf("done x"))
        assertTrue("Installed apps: Clock, Settings" in requests[0])
        assertTrue("Installed apps" !in requests[1])
    }

    @Test fun doneCountsOnlyAfterSeeingTheResult() {
        assertEquals("Really done", run(listOf("tap 1,2\ndone Too early"), listOf("done Really done")))
        assertTrue("not finished yet" in requests[1])
    }

    @Test fun stopsTheReplyWhenACommandFails() {
        run(listOf("open Nope\ntap 1,2"), listOf("done x"))
        assertEquals(listOf("open[]Nope"), seen)
        assertTrue("no app called Nope" in requests[1])
    }

    @Test fun answerGoesBackToTheModelAndEndsTheReply() {
        run(listOf("ask Send it?\ntap 1,2"), listOf("done x"))
        assertEquals(emptyList<String>(), seen)
        assertTrue("user: Yes" in requests[1])
    }

    @Test fun stopsAModelThatRepeatsItself() {
        val result = run(*Array(6) { listOf("tap 1,2") })
        assertTrue("kept repeating" in result)
        assertTrue("exactly the same commands" !in requests[1])
        assertTrue("exactly the same commands" in requests[2])
    }

    @Test fun wordsFromTheUserReplaceTheReplyInProgress() {
        lateinit var agent: Agent
        hearDuringTap = { agent.hear("no, the other one") }
        assertEquals("ok", run(listOf("tap 1,2\ntap 3,4\ndone Wrong one"), listOf("done ok")) { agent = it })
        assertEquals(listOf("tap[1, 2]"), seen)
        assertTrue("user: no, the other one" in requests[1])
    }

    @Test fun wordsSaidDuringThePictureCountAtOnce() {
        lateinit var agent: Agent
        hearDuringLook = { agent.hear("faster") }
        assertEquals("ok", run(listOf("done ok")) { agent = it })
        assertTrue("user: faster" in requests.single())
    }

    @Test fun retriesABusyServer() = assertEquals("ok", run(503, listOf("done ok")))

    @Test fun reportsAWrongKeyAtOnce() {
        val error = runCatching { run(401) }.exceptionOrNull()
        assertEquals(401, (error as ServerError).status)
        assertEquals(1, requests.size)
    }
}
