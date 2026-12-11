package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.llm.Usage
import io.github.sylphs74.pocketsecretary.llm.UsageMeter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsageMeterTest {
    @Test fun openAiResponses() {
        val o = JSONObject("""{"usage":{"input_tokens":1200,"input_tokens_details":{"cached_tokens":1000},"output_tokens":80}}""")
        assertEquals(Usage(1200, 1000, 80), UsageMeter.parse(o))
    }

    @Test fun openAiChat() {
        val o = JSONObject("""{"usage":{"prompt_tokens":500,"completion_tokens":40,"prompt_tokens_details":{"cached_tokens":256}}}""")
        assertEquals(Usage(500, 256, 40), UsageMeter.parse(o))
    }

    @Test fun claudeCountsCacheSeparately() {
        val o = JSONObject("""{"usage":{"input_tokens":100,"cache_read_input_tokens":900,"cache_creation_input_tokens":0,"output_tokens":50}}""")
        assertEquals(Usage(1000, 900, 50), UsageMeter.parse(o))
    }

    @Test fun gemini() {
        val o = JSONObject("""{"usageMetadata":{"promptTokenCount":300,"candidatesTokenCount":20,"thoughtsTokenCount":10,"cachedContentTokenCount":100}}""")
        assertEquals(Usage(300, 100, 30), UsageMeter.parse(o))
    }

    @Test fun none() {
        assertNull(UsageMeter.parse(JSONObject("{}")))
    }
}
