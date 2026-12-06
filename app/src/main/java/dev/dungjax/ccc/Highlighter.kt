package dev.dungjax.ccc

import android.text.Editable
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import java.util.regex.Pattern

object Highlighter {
    const val BG = 0xFF1E1E1E.toInt()
    const val FG = 0xFFD4D4D4.toInt()
    private const val C_COMMENT = 0xFF6A9955.toInt()
    private const val C_STRING = 0xFFCE9178.toInt()
    private const val C_PREPROC = 0xFFC586C0.toInt()
    private const val C_NUMBER = 0xFFB5CEA8.toInt()
    private const val C_TYPE = 0xFF4EC9B0.toInt()
    private const val C_KEYWORD = 0xFF569CD6.toInt()

    private class Span(color: Int) : ForegroundColorSpan(color)

    private const val TYPES =
        "int|char|short|long|float|double|bool|void|signed|unsigned|auto|size_t|string|vector|map|set|" +
            "unordered_map|unordered_set|pair|array|deque|list|stack|queue|priority_queue|wchar_t|" +
            "char8_t|char16_t|char32_t|int8_t|int16_t|int32_t|int64_t|uint8_t|uint16_t|uint32_t|uint64_t"

    private const val KEYWORDS =
        "alignas|alignof|asm|break|case|catch|class|concept|const|consteval|constexpr|constinit|" +
            "const_cast|continue|co_await|co_return|co_yield|decltype|default|delete|do|dynamic_cast|" +
            "else|enum|explicit|export|extern|false|final|for|friend|goto|if|inline|mutable|namespace|" +
            "new|noexcept|nullptr|operator|override|private|protected|public|register|reinterpret_cast|" +
            "requires|return|sizeof|static|static_assert|static_cast|struct|switch|template|this|" +
            "thread_local|throw|true|try|typedef|typeid|typename|union|using|virtual|volatile|while|std"

    private val pattern: Pattern = Pattern.compile(
        """(//[^\n]*|/\*[\s\S]*?(?:\*/|\z))""" +
            """|("[^"\\\n]*+(?:\\.[^"\\\n]*+)*+"?+|'[^'\\\n]*+(?:\\.[^'\\\n]*+)*+'?+)""" +
            """|(^[ \t]*#[ \t]*\w+)""" +
            """|(\b(?:0[xX][0-9a-fA-F]+|\d+\.?\d*(?:[eE][+-]?\d+)?)[uUlLfF]*\b)""" +
            """|(\b(?:$TYPES)\b)""" +
            """|(\b(?:$KEYWORDS)\b)""",
        Pattern.MULTILINE,
    )

    fun apply(text: Editable) {
        for (s in text.getSpans(0, text.length, Span::class.java)) text.removeSpan(s)
        val m = pattern.matcher(text)
        while (m.find()) {
            val color = when {
                m.start(1) >= 0 -> C_COMMENT
                m.start(2) >= 0 -> C_STRING
                m.start(3) >= 0 -> C_PREPROC
                m.start(4) >= 0 -> C_NUMBER
                m.start(5) >= 0 -> C_TYPE
                else -> C_KEYWORD
            }
            text.setSpan(Span(color), m.start(), m.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}
