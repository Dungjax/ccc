package dev.dungjax.ccc

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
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
                    uiHandler.removeCallbacks(highlightTask)
                    uiHandler.postDelayed(highlightTask, 200)
                }
            })
        }
        val editorScroll = AcceleratedScrollView(this, prioritizeVerticalScroll = true).apply {
            isFillViewport = true
            setBackgroundColor(Highlighter.BG)
            addView(editor, ViewGroup.LayoutParams(-1, -2))
        }
        root.addView(editorScroll, LinearLayout.LayoutParams(-1, 0, 3f))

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
        menu.add(0, ID_TOOLCHAIN, 5, "Cài toolchain")
        menu.add(0, ID_SETTINGS, 6, "Cài đặt biên dịch")
        menu.add(0, ID_SDL_SAMPLE, 7, "Mẫu SDL3 (đồ họa)")
        menu.add(0, ID_CLEAR, 8, "Xóa output")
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
    private class AcceleratedScrollView(
        context: android.content.Context,
        private val prioritizeVerticalScroll: Boolean = false,
    ) : ScrollView(context) {
        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            // EditText requests that its parent never intercept touch events. That prevents
            // this ScrollView from taking over vertical drag/fling gestures in the editor.
            // Keep the normal behavior for output, but let the editor's vertical scroll
            // container intercept after the usual touch slop has been crossed.
            if (!prioritizeVerticalScroll) {
                super.requestDisallowInterceptTouchEvent(disallowIntercept)
            }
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
