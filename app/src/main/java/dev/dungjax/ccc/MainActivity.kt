package dev.dungjax.ccc

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var editor: EditText
    private lateinit var lineNumbers: LineNumberView
    private lateinit var output: TextView
    private lateinit var outScroll: ScrollView
    private lateinit var stdinBox: EditText
    private lateinit var fileLabel: TextView
    private lateinit var prefs: SharedPreferences
    private val runner by lazy { Runner(this) }
    private val uiHandler = Handler(Looper.getMainLooper())
    private val highlightTask = Runnable { Highlighter.apply(editor.text) }

    private var currentName = "main.cpp"
    private var dirty = false
    private var busy = false

    private val projects: File get() = File(filesDir, "projects").apply { mkdirs() }

    private companion object {
        const val REQ_OPEN = 1
        const val REQ_EXPORT = 2
        const val ID_RUN = 1
        const val ID_NEW = 2
        const val ID_FILES = 3
        const val ID_OPEN = 4
        const val ID_EXPORT = 5
        const val ID_TOOLCHAIN = 6
        const val ID_SETTINGS = 7
        const val ID_CLEAR = 8
        const val ID_SDL_SAMPLE = 9
        const val ID_FIND_REPLACE = 10
        const val MAX_OUTPUT = 200_000

        const val TEMPLATE = """#include <iostream>
#include <vector>
#include <string>

int main() {
    std::vector<std::string> names = {"Android", "clang", "C++"};
    for (const auto& n : names) {
        std::cout << "Xin chào, " << n << "!" << std::endl;
    }
    return 0;
}
"""
        const val SDL_TEMPLATE = """#include <SDL3/SDL.h>
#include <SDL3/SDL_main.h>

// Chạm/kéo trên màn hình để di chuyển hình vuông. Log: SDL_Log (xem bằng logcat).
int main(int argc, char* argv[]) {
    if (!SDL_Init(SDL_INIT_VIDEO)) {
        SDL_Log("SDL_Init lỗi: %s", SDL_GetError());
        return 1;
    }

    SDL_Window* window = nullptr;
    SDL_Renderer* renderer = nullptr;
    if (!SDL_CreateWindowAndRenderer("CCC SDL3", 0, 0, SDL_WINDOW_FULLSCREEN, &window, &renderer)) {
        SDL_Log("Tạo cửa sổ lỗi: %s", SDL_GetError());
        return 1;
    }

    float x = 200.0f, y = 200.0f;
    Uint8 hue = 0;
    bool running = true;

    while (running) {
        SDL_Event e;
        while (SDL_PollEvent(&e)) {
            if (e.type == SDL_EVENT_QUIT) running = false;
            if (e.type == SDL_EVENT_MOUSE_MOTION) { x = e.motion.x; y = e.motion.y; }
            if (e.type == SDL_EVENT_MOUSE_BUTTON_DOWN) { x = e.button.x; y = e.button.y; hue += 40; }
        }

        SDL_SetRenderDrawColor(renderer, 20, 24, 36, 255);
        SDL_RenderClear(renderer);

        SDL_FRect box = { x - 60.0f, y - 60.0f, 120.0f, 120.0f };
        SDL_SetRenderDrawColor(renderer, 80 + hue / 2, 160, 255 - hue / 2, 255);
        SDL_RenderFillRect(renderer, &box);

        SDL_RenderPresent(renderer);
        SDL_Delay(16);
    }

    SDL_DestroyRenderer(renderer);
    SDL_DestroyWindow(window);
    SDL_Quit();
    return 0;
}
"""
        const val DEFAULT_FLAGS = "-std=c++17 -O1 -Wall"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            init()
        } catch (t: Throwable) {
            showFatal(App.stackTrace(t))
        }
    }

    private fun showFatal(text: String) {
        val tv = TextView(this).apply {
            this.text = "CCC gặp lỗi khi khởi động. Hãy chụp màn hình hoặc sao chép nội dung này gửi cho người phát triển:\n\n$text"
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            textSize = 12f
        }
        setContentView(ScrollView(this).apply { addView(tv) })
    }

    private fun init() {
        prefs = getSharedPreferences("ccc", MODE_PRIVATE)
        buildUi()

        currentName = prefs.getString("current", "main.cpp") ?: "main.cpp"
        val f = File(projects, currentName)
        editor.setText(if (f.isFile) f.readText() else TEMPLATE)
        dirty = !f.isFile
        updateLabel()
        Highlighter.apply(editor.text)

        val crash = File(filesDir, "crash.txt")
        if (crash.isFile) {
            append("Lần chạy trước app bị crash:\n" + crash.readText() + "\n")
            crash.delete()
        }
        if (!Toolchain.isInstalled(this)) {
            append("Chưa có trình biên dịch clang. Mở menu ⋮ → \"Cài toolchain\" để tải (cần Internet, một lần).\n")
        }
    }

    // ---------------------------------------------------------------- UI

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics,
    ).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Highlighter.BG)
        }

        fileLabel = TextView(this).apply {
            setTextColor(0xFF9CDCFE.toInt())
            setBackgroundColor(0xFF2D2D2D.toInt())
            setPadding(dp(12), dp(6), dp(12), dp(6))
            typeface = Typeface.MONOSPACE
            textSize = 13f
        }
        root.addView(fileLabel, LinearLayout.LayoutParams(-1, -2))

        editor = EditText(this).apply {
            setBackgroundColor(Highlighter.BG)
            setTextColor(Highlighter.FG)
            typeface = Typeface.MONOSPACE
            textSize = 14f
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setPadding(dp(8), dp(6), dp(8), dp(6))
            filters = arrayOf(autoIndentFilter())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    dirty = true
                    if (::lineNumbers.isInitialized) lineNumbers.updateLineCount(s)
                    uiHandler.removeCallbacks(highlightTask)
                    uiHandler.postDelayed(highlightTask, 200)
                }
            })
        }
        lineNumbers = LineNumberView(this, editor)
        val editorScroll = AcceleratedScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Highlighter.BG)
            onScrollChangedCallback = { lineNumbers.invalidate() }
            addView(editor, ViewGroup.LayoutParams(-1, -2))
        }
        lineNumbers.scrollView = editorScroll
        editor.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            lineNumbers.invalidate()
        }

        val editorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Highlighter.BG)
            addView(lineNumbers, LinearLayout.LayoutParams(-2, -1))
            addView(editorScroll, LinearLayout.LayoutParams(0, -1, 1f))
        }
        root.addView(editorRow, LinearLayout.LayoutParams(-1, 0, 3f))

        root.addView(symbolBar(), LinearLayout.LayoutParams(-1, -2))

        stdinBox = EditText(this).apply {
            hint = "stdin (dữ liệu nhập cho chương trình)"
            setHintTextColor(0xFF777777.toInt())
            setTextColor(Highlighter.FG)
            setBackgroundColor(0xFF2D2D2D.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 13f
            maxLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        root.addView(stdinBox, LinearLayout.LayoutParams(-1, -2))

        output = TextView(this).apply {
            setTextColor(0xFFCCCCCC.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        outScroll = AcceleratedScrollView(this).apply {
            setBackgroundColor(0xFF111111.toInt())
            addView(output, ViewGroup.LayoutParams(-1, -2))
        }
        root.addView(outScroll, LinearLayout.LayoutParams(-1, 0, 2f))

        setContentView(root)
    }

    private fun symbolBar(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val symbols = listOf(
            "Tab", "{", "}", "(", ")", "[", "]", ";", "<", ">", "#", "\"", "'",
            "=", "&", "*", "/", ":", "!", "|", "\\", "_",
        )
        for (sym in symbols) {
            row.addView(
                Button(this).apply {
                    text = sym
                    transformationMethod = null
                    isFocusable = false
                    minWidth = dp(40)
                    minimumWidth = dp(40)
                    minHeight = dp(40)
                    minimumHeight = dp(40)
                    setPadding(dp(6), 0, dp(6), 0)
                    setOnClickListener { insert(if (sym == "Tab") "    " else sym) }
                },
                LinearLayout.LayoutParams(-2, -2),
            )
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xFF2D2D2D.toInt())
            addView(row)
        }
    }

    private fun insert(s: String) {
        val a = editor.selectionStart.coerceAtLeast(0)
        val b = editor.selectionEnd.coerceAtLeast(0)
        editor.text.replace(minOf(a, b), maxOf(a, b), s)
    }

    private fun autoIndentFilter() = InputFilter { source, start, end, dest, dstart, _ ->
        if (end - start == 1 && source[start] == '\n') {
            val lineStart = dest.toString().lastIndexOf('\n', dstart - 1) + 1
            val prev = dest.subSequence(lineStart, dstart).toString()
            val indent = prev.takeWhile { it == ' ' || it == '\t' }
            val extra = if (prev.trimEnd().endsWith("{")) "    " else ""
            "\n$indent$extra"
        } else {
            null
        }
    }

    private fun updateLabel() {
        fileLabel.text = currentName + if (dirty) " •" else ""
    }

    private fun append(s: String) {
        runOnUiThread {
            output.append(s)
            val len = output.text.length
            if (len > MAX_OUTPUT) {
                output.text = "…(đã cắt bớt)…\n" + output.text.subSequence(len - MAX_OUTPUT / 2, len)
            }
            outScroll.post { outScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    // ---------------------------------------------------------------- Menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, ID_RUN, 0, "▶ Chạy").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, ID_NEW, 1, "Tệp mới")
        menu.add(0, ID_FILES, 2, "Tệp đã lưu")
        menu.add(0, ID_OPEN, 3, "Mở từ thiết bị")
        menu.add(0, ID_EXPORT, 4, "Xuất ra thiết bị")
        menu.add(0, ID_FIND_REPLACE, 5, "Tìm & thay thế")
        menu.add(0, ID_TOOLCHAIN, 6, "Cài toolchain")
        menu.add(0, ID_SETTINGS, 7, "Cài đặt biên dịch")
        menu.add(0, ID_SDL_SAMPLE, 8, "Mẫu SDL3 (đồ họa)")
        menu.add(0, ID_CLEAR, 9, "Xóa output")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            ID_RUN -> if (busy) { runner.stop() } else { runProgram() }
            ID_NEW -> askNewFile()
            ID_FILES -> showFiles()
            ID_OPEN -> startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                },
                REQ_OPEN,
            )
            ID_EXPORT -> startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/x-c++src"
                    putExtra(Intent.EXTRA_TITLE, currentName)
                },
                REQ_EXPORT,
            )
            ID_FIND_REPLACE -> showFindReplace()
            ID_TOOLCHAIN -> installToolchain()
            ID_SETTINGS -> showSettings()
            ID_SDL_SAMPLE -> load("sdl_demo.cpp", SDL_TEMPLATE)
            ID_CLEAR -> output.text = ""
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    // ---------------------------------------------------------------- Files

    private fun safeName(raw: String): String {
        var n = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (n.isEmpty()) n = "main.cpp"
        if (!n.contains('.')) n += ".cpp"
        return n
    }

    private fun save() {
        File(projects, currentName).writeText(editor.text.toString())
        prefs.edit().putString("current", currentName).apply()
        dirty = false
        updateLabel()
    }

    private fun load(name: String, text: String?) {
        if (dirty) save()
        currentName = name
        val f = File(projects, name)
        val content = text ?: if (f.isFile) f.readText() else TEMPLATE
        editor.setText(content)
        editor.setSelection(0)
        if (text != null || !f.isFile) {
            save()
        }
        dirty = false
        updateLabel()
        Highlighter.apply(editor.text)
    }

    private fun askNewFile() {
        val input = EditText(this).apply { setText("untitled.cpp") }
        AlertDialog.Builder(this)
            .setTitle("Tệp mới")
            .setView(input)
            .setPositiveButton("Tạo") { _, _ -> load(safeName(input.text.toString()), TEMPLATE) }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showFindReplace() {
        val selectionStart = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
        val selectionEnd = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
        val selectedText = if (selectionEnd > selectionStart) {
            editor.text.subSequence(selectionStart, selectionEnd).toString()
        } else {
            ""
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(8))
        }

        val findInput = EditText(this).apply {
            hint = "Nội dung cần tìm"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            if (selectedText.isNotBlank() && !selectedText.contains("\n")) {
                setText(selectedText)
                setSelection(text.length)
            }
        }
        val replaceInput = EditText(this).apply {
            hint = "Thay bằng"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val caseSensitive = CheckBox(this).apply {
            text = "Phân biệt chữ hoa / chữ thường"
            isChecked = false
        }
        val status = TextView(this).apply {
            text = "Nhập nội dung cần tìm"
            setTextColor(0xFF9CDCFE.toInt())
            textSize = 13f
            setPadding(0, dp(4), 0, dp(8))
        }

        panel.addView(findInput, LinearLayout.LayoutParams(-1, -2))
        panel.addView(replaceInput, LinearLayout.LayoutParams(-1, -2))
        panel.addView(caseSensitive, LinearLayout.LayoutParams(-1, -2))
        panel.addView(status, LinearLayout.LayoutParams(-1, -2))

        fun buttonRow(vararg actions: Pair<String, () -> Unit>): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                for ((label, action) in actions) {
                    addView(
                        Button(this@MainActivity).apply {
                            text = label
                            transformationMethod = null
                            setOnClickListener { action() }
                        },
                        LinearLayout.LayoutParams(0, -2, 1f).apply {
                            marginEnd = dp(4)
                        },
                    )
                }
            }
        }

        fun query() = findInput.text.toString()
        fun ignoreCase() = !caseSensitive.isChecked

        fun findNext(): Boolean {
            val needle = query()
            if (needle.isEmpty()) {
                status.text = "Hãy nhập nội dung cần tìm"
                return false
            }
            val content = editor.text.toString()
            val a = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
            val b = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
            val selectionIsMatch = b > a && content.regionMatches(
                a, needle, 0, needle.length, ignoreCase(),
            )
            val from = if (selectionIsMatch) b else editor.selectionEnd.coerceAtLeast(0)
            var index = content.indexOf(needle, from.coerceAtMost(content.length), ignoreCase())
            val wrapped = index < 0
            if (wrapped) index = content.indexOf(needle, 0, ignoreCase())
            if (index < 0) {
                status.text = "Không tìm thấy “$needle”"
                return false
            }
            editor.requestFocus()
            editor.setSelection(index, index + needle.length)
            val total = countMatches(content, needle, ignoreCase())
            status.text = "Kết quả ${countMatches(content.substring(0, index + needle.length), needle, ignoreCase())}/$total" +
                if (wrapped) " · Đã quay về đầu" else ""
            return true
        }

        fun findPrevious(): Boolean {
            val needle = query()
            if (needle.isEmpty()) {
                status.text = "Hãy nhập nội dung cần tìm"
                return false
            }
            val content = editor.text.toString()
            val a = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
            val b = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
            var index = content.lastIndexOf(needle, a - 1, ignoreCase())
            val wrapped = index < 0
            if (wrapped) index = content.lastIndexOf(needle, content.length - needle.length, ignoreCase())
            if (index < 0) {
                status.text = "Không tìm thấy “$needle”"
                return false
            }
            editor.requestFocus()
            editor.setSelection(index, index + needle.length)
            val total = countMatches(content, needle, ignoreCase())
            val before = content.substring(0, index)
            val position = countMatches(before, needle, ignoreCase()) + 1
            status.text = "Kết quả $position/$total" + if (wrapped) " · Đã quay về cuối" else ""
            return true
        }

        fun replaceCurrent() {
            val needle = query()
            if (needle.isEmpty()) {
                status.text = "Hãy nhập nội dung cần tìm"
                return
            }
            val a = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
            val b = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
            val content = editor.text.toString()
            val selectedIsMatch = b > a && content.regionMatches(
                a, needle, 0, needle.length, ignoreCase(),
            )
            if (!selectedIsMatch) {
                if (findNext()) status.text = "Đã chọn kết quả. Nhấn “Thay thế” lần nữa để thay."
                return
            }

            val replacement = replaceInput.text.toString()
            editor.text.replace(a, b, replacement)
            val cursor = (a + replacement.length).coerceIn(0, editor.text.length)
            editor.setSelection(cursor)
            val remaining = countMatches(editor.text.toString(), needle, ignoreCase())
            if (remaining > 0) findNext()
            status.text = "Đã thay thế 1 kết quả · Còn $remaining kết quả"
        }

        fun replaceAll() {
            val needle = query()
            if (needle.isEmpty()) {
                status.text = "Hãy nhập nội dung cần tìm"
                return
            }
            val content = editor.text.toString()
            val positions = mutableListOf<Int>()
            var at = content.indexOf(needle, 0, ignoreCase())
            while (at >= 0) {
                positions.add(at)
                at = content.indexOf(needle, at + needle.length, ignoreCase())
            }
            if (positions.isEmpty()) {
                status.text = "Không tìm thấy “$needle”"
                return
            }

            val replacement = replaceInput.text.toString()
            val oldCursor = editor.selectionStart.coerceAtLeast(0)
            val shiftBeforeCursor = positions
                .filter { it < oldCursor }
                .sumOf { replacement.length - needle.length }
            val editable = editor.text
            for (position in positions.asReversed()) {
                editable.replace(position, position + needle.length, replacement)
            }
            editor.setSelection((oldCursor + shiftBeforeCursor).coerceIn(0, editable.length))
            status.text = "Đã thay thế tất cả: ${positions.size} kết quả"
        }

        panel.addView(
            buttonRow(
                "Tìm trước" to { findPrevious() },
                "Tìm tiếp" to { findNext() },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )
        panel.addView(
            buttonRow(
                "Thay thế" to { replaceCurrent() },
                "Thay tất cả" to { replaceAll() },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )

        AlertDialog.Builder(this)
            .setTitle("Tìm & thay thế")
            .setView(panel)
            .setNegativeButton("Đóng", null)
            .show()
        findInput.requestFocus()
    }

    private fun countMatches(text: String, needle: String, ignoreCase: Boolean): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var at = text.indexOf(needle, 0, ignoreCase)
        while (at >= 0) {
            count++
            at = text.indexOf(needle, at + needle.length, ignoreCase)
        }
        return count
    }

    private fun showFiles() {
        if (dirty) save()
        val files = projects.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
        if (files.isEmpty()) {
            Toast.makeText(this, "Chưa có tệp nào", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Tệp đã lưu")
            .setItems(files.map { it.name }.toTypedArray()) { _, i -> load(files[i].name, null) }
            .setNegativeButton("Đóng", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri: Uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        try {
            when (requestCode) {
                REQ_OPEN -> {
                    val text = contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
                    load(safeName(displayName(uri) ?: "opened.cpp"), text)
                }
                REQ_EXPORT -> {
                    contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use {
                        it.write(editor.text.toString())
                    }
                    Toast.makeText(this, "Đã xuất tệp", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Lỗi: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun displayName(uri: Uri): String? =
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) c.getString(i) else null
        }

    // ---------------------------------------------------------------- Toolchain & settings

    private fun url() = prefs.getString("url", Toolchain.DEFAULT_URL) ?: Toolchain.DEFAULT_URL
    private fun flags() = prefs.getString("flags", DEFAULT_FLAGS) ?: DEFAULT_FLAGS
    private fun timeout() = prefs.getLong("timeout", 10L)

    private fun installToolchain(then: (() -> Unit)? = null) {
        if (busy) return
        busy = true
        thread {
            try {
                Toolchain.install(this, url()) { append(it) }
                busy = false
                runOnUiThread { then?.invoke() }
            } catch (e: Exception) {
                busy = false
                append("Lỗi cài toolchain: ${e.message}\n")
            }
        }
    }

    private fun showSettings() {
        val lay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        fun field(label: String, value: String): EditText {
            lay.addView(TextView(this).apply { text = label })
            return EditText(this).apply { setText(value); setSingleLine(true) }.also { lay.addView(it) }
        }
        val fUrl = field("URL gói toolchain (.zip)", url())
        val fFlags = field("Cờ biên dịch", flags())
        val fTime = field("Giới hạn thời gian chạy (giây)", timeout().toString())
        AlertDialog.Builder(this)
            .setTitle("Cài đặt biên dịch")
            .setView(lay)
            .setPositiveButton("Lưu") { _, _ ->
                prefs.edit()
                    .putString("url", fUrl.text.toString().trim())
                    .putString("flags", fFlags.text.toString())
                    .putLong("timeout", fTime.text.toString().toLongOrNull()?.coerceIn(1, 3600) ?: 10L)
                    .apply()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    // ---------------------------------------------------------------- Build & run

    private fun runProgram() {
        if (!Toolchain.isInstalled(this)) {
            AlertDialog.Builder(this)
                .setTitle("Chưa có clang")
                .setMessage("Tải trình biên dịch về máy ngay bây giờ? (một lần, cần Internet)")
                .setPositiveButton("Tải") { _, _ -> installToolchain { runProgram() } }
                .setNegativeButton("Hủy", null)
                .show()
            return
        }
        save()
        val src = File(projects, currentName)
        val stdin = stdinBox.text.toString()
        val flags = flags()
        val limit = timeout()
        val sdl = Sdl.isSdlSource(editor.text.toString())
        if (sdl && !Sdl.hasLib(this)) {
            output.text = "APK này chưa có SDL3 (thiếu libSDL3.so). Hãy cài bản APK mới nhất.\n"
            return
        }
        output.text = ""
        busy = true
        thread {
            try {
                val bin = runner.build(src, flags, sdl) { append(it) }
                if (bin != null) {
                    if (sdl) {
                        append("[Đang mở cửa sổ SDL3... Thoát bằng nút Back. SDL_Log xem bằng logcat]\n")
                        runOnUiThread { launchSdl(bin) }
                    } else {
                        runner.run(bin, stdin, limit) { append(it) }
                    }
                }
            } catch (e: Exception) {
                append("Lỗi: ${e.message}\n")
            } finally {
                busy = false
            }
        }
    }

    private fun launchSdl(lib: File) {
        startActivity(
            Intent(this, SDLAppActivity::class.java)
                .putExtra("lib", lib.path)
                .putExtra("cxx", File(Toolchain.usr(this), "lib/libc++_shared.so").path),
        )
    }

    override fun onPause() {
        super.onPause()
        if (dirty) save()
    }

    /**
     * Gives touch flings more travel without changing the 1:1 movement while the finger is down.
     * A 1.4x velocity boost is roughly 2x the fling distance.
     */
    private class LineNumberView(
        context: android.content.Context,
        private val editor: EditText,
    ) : View(context) {
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF858585.toInt()
            textAlign = Paint.Align.RIGHT
            textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics,
            )
            typeface = Typeface.MONOSPACE
        }
        private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF333333.toInt()
            strokeWidth = dp(1).toFloat()
        }
        private var lineCount = 1
        private var gutterWidth = dp(36)
        var scrollView: ScrollView? = null

        private fun dp(value: Int): Int = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics,
        ).toInt()

        fun updateLineCount(text: CharSequence?) {
            val count = 1 + (text?.count { it == '\\n' } ?: 0)
            if (count != lineCount) {
                lineCount = count
                val wantedWidth = (textPaint.measureText(count.toString()).toInt() + dp(18))
                    .coerceAtLeast(dp(36))
                if (wantedWidth != gutterWidth) {
                    gutterWidth = wantedWidth
                    requestLayout()
                }
            }
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(gutterWidth, resolveSize(0, heightMeasureSpec))
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val layout = editor.layout ?: return
            val text = editor.text
            val maxLine = 1 + text.count { it == '\\n' }
            val scrollY = scrollView?.scrollY ?: 0
            var lineStart = 0

            for (lineIndex in 0 until maxLine) {
                val visualLine = layout.getLineForOffset(lineStart.coerceAtMost(text.length))
                val baseline = editor.totalPaddingTop + layout.getLineBaseline(visualLine) - scrollY
                if (baseline >= -textPaint.textSize && baseline <= height + textPaint.textSize) {
                    canvas.drawText(
                        (lineIndex + 1).toString(),
                        width - dp(7).toFloat(),
                        baseline.toFloat(),
                        textPaint,
                    )
                }
                if (lineIndex < maxLine - 1) {
                    val newline = text.indexOf('\\n', lineStart)
                    lineStart = if (newline >= 0) newline + 1 else text.length
                }
            }

            canvas.drawLine(
                width - dp(1).toFloat(), 0f,
                width - dp(1).toFloat(), height.toFloat(),
                dividerPaint,
            )
        }
    }

    private class AcceleratedScrollView(context: android.content.Context) : ScrollView(context) {
        var onScrollChangedCallback: (() -> Unit)? = null

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            onScrollChangedCallback?.invoke()
        }

        override fun fling(velocityY: Int) {
            val boostedVelocity = (velocityY.toDouble() * FLING_BOOST)
                .toInt()
                .coerceIn(-MAX_FLING_VELOCITY, MAX_FLING_VELOCITY)
            super.fling(boostedVelocity)
        }

        companion object {
            private const val FLING_BOOST = 1.4
            private const val MAX_FLING_VELOCITY = 18_000
        }
    }
}
