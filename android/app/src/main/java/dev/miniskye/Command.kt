package dev.miniskye

/** One line of the model's reply. The language is described in shared/prompt.txt. */
data class Command(val name: String, val numbers: List<Int>, val text: String)

private val shapes = mapOf(
    "tap" to Regex("""(\d{1,5})\s*,\s*(\d{1,5})"""),
    "hold" to Regex("""(\d{1,5})\s*,\s*(\d{1,5})"""),
    "swipe" to Regex("""(\d{1,5})\s*,\s*(\d{1,5})\s+(\d{1,5})\s*,\s*(\d{1,5})(?:\s+(\d{1,4}))?"""),
    "wait" to Regex("""(\d{1,5})"""),
)
private val byName = setOf("tap", "hold")
private val bare = setOf("clear", "enter", "back", "home")
private val withText = setOf("type", "open", "say", "ask", "done")

/** Null for anything that is not a command. Models sometimes mix in prose, and that must never act. */
fun parseCommand(line: String): Command? {
    val trimmed = line.trim()
    val name = trimmed.substringBefore(' ')
    val rest = trimmed.substringAfter(' ', "").trim()
    return when (name) {
        in shapes -> shapes.getValue(name).matchEntire(rest)
            ?.let { Command(name, it.groupValues.drop(1).filter(String::isNotEmpty).map(String::toInt), "") }
            ?: rest.trim('"', '“', '”').takeIf { name in byName && it.any(Char::isLetter) }?.let { Command(name, emptyList(), it) }
        in bare -> if (rest.isEmpty()) Command(name, emptyList(), "") else null
        in withText -> if (rest.isNotEmpty()) Command(name, emptyList(), rest) else null
        else -> null
    }
}
