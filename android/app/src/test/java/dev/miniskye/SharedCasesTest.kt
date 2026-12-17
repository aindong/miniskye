package dev.miniskye

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The iOS app runs the same file. */
class SharedCasesTest {
    private val cases = JSONObject(File("../../shared/cases.json").readText())

    @Test fun commands() = cases.getJSONArray("commands").forEachPair { line, expected ->
        val command = parseCommand(line)?.let { JSONArray(listOf(it.name, JSONArray(it.numbers), it.text)).toString() }
        assertEquals(line, if (expected == JSONObject.NULL) null else expected.toString(), command)
    }

    @Test fun answers() = cases.getJSONArray("answers").forEachPair { words, expected ->
        assertEquals(expected, plainAnswer(words))
    }

    @Test fun servers() = cases.getJSONArray("servers").forEachPair { address, expected ->
        assertEquals(address, expected, isSafeServer(address))
    }

    private fun JSONArray.forEachPair(check: (String, Any) -> Unit) {
        assert(length() > 0)
        for (i in 0 until length()) getJSONArray(i).let { check(it.getString(0), it.get(1)) }
    }
}
