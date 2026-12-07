package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.core.connector.AiConnector
import io.github.sylphs74.pocketsecretary.core.connector.AiProtocol
import io.github.sylphs74.pocketsecretary.core.connector.InvalidConnectorException
import io.github.sylphs74.pocketsecretary.core.connector.TemplateClient
import io.github.sylphs74.pocketsecretary.llm.Turn
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class AiConnectorTest {

    /** 同梱の標準コネクターと、仕様書の例がすべて仕様どおりに読めること。 */
    @Test fun bundledConnectorsAreValid() {
        val dir = listOf(File("src/main/assets/ai-connectors"), File("app/src/main/assets/ai-connectors")).first { it.isDirectory }
        val files = dir.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertEquals(6, files.size)
        val ids = files.map { AiConnector.parse(it.readText(), bundled = true).id }.toSet()
        assertEquals(setOf("openai", "claude", "gemini", "perplexity", "compat", "local"), ids)
        val local = AiConnector.parse(File(dir, "local.json").readText())
        assertEquals(AiProtocol.LITERT_LM, local.protocol)
        assertTrue(!local.vision && !local.webSearch && local.baseUrl.isEmpty())
        val openai = AiConnector.parse(File(dir, "openai.json").readText())
        assertEquals(AiProtocol.OPENAI_RESPONSES, openai.protocol)
        assertEquals("OPENAI_API", openai.refKey)
        assertTrue(openai.streaming && openai.webSearch && openai.vision)
    }

    @Test fun specExamplesAreValid() {
        val doc = listOf(File("../docs/AI_CONNECTOR_SPEC.md"), File("docs/AI_CONNECTOR_SPEC.md")).first { it.isFile }.readText()
        val examples = Regex("```json\\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(doc).map { it.groupValues[1] }
            .filter { it.contains("\"spec\"") }.toList()
        assertTrue(examples.size >= 3)
        examples.forEach { AiConnector.parse(it) }
    }

    @Test fun localLlmNeedsNoKey() {
        try {
            AiConnector.parse("""{"spec":"pocketsecretary.ai-connector/1","id":"my-local","name":"x","protocol":"litert-lm","auth":{"type":"bearer"}}""")
            fail()
        } catch (e: InvalidConnectorException) {
            assertEquals(1, e.errors.size)
        }
    }

    @Test fun reportsAllProblems() {
        try {
            AiConnector.parse("""{"spec":"x","id":"A","protocol":"nope","baseUrl":"ftp://x"}""")
            fail()
        } catch (e: InvalidConnectorException) {
            assertTrue(e.errors.size >= 5)
        }
    }

    @Test fun templateBuildsRequestAndReadsReply() {
        val def = AiConnector.parse(
            """
            {"spec":"pocketsecretary.ai-connector/1","id":"my-llm","name":"My LLM","protocol":"template",
             "baseUrl":"https://llm.example.com/api","auth":{"type":"header","name":"X-Key"},
             "template":{"path":"/chat","body":{"model":"{{model}}","system":"{{system}}","messages":"{{messages}}","max":"{{maxTokens}}"},
               "message":{"who":"{{role}}","say":"{{text}}"},"roles":{"assistant":"bot"},
               "response":{"text":"result.reply","sources":{"path":"result.refs","url":"link","title":"name"}}}}
            """.trimIndent(),
        )
        val c = TemplateClient(def, "k", "m1", def.baseUrl)
        val body = c.request("あなたは秘書", listOf(Turn("user", "こんにちは"), Turn("assistant", "はい"), Turn("user", "天気は？")), 500)
        assertEquals("m1", body.getString("model"))
        assertEquals("あなたは秘書", body.getString("system"))
        assertEquals(500, body.getInt("max"))
        assertEquals(3, body.getJSONArray("messages").length())
        assertEquals("bot", body.getJSONArray("messages").getJSONObject(1).getString("who"))
        val reply = c.parse(JSONObject("""{"result":{"reply":"晴れです","refs":[{"link":"https://w.example.com","name":"天気"}]}}"""))
        assertEquals("晴れです", reply.text)
        assertEquals("https://w.example.com", reply.sources.single().url)
        // システムの指示が空なら項目ごと送らない
        assertTrue(!c.request("", listOf(Turn("user", "a")), 10).has("system"))
    }
}
