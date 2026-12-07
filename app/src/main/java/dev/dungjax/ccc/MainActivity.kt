package dev.dungjax.ccc

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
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
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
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
    private lateinit var outputPanel: LinearLayout
    private lateinit var stdinBox: EditText
    private lateinit var tabsScroll: HorizontalScrollView
    private lateinit var tabsContainer: LinearLayout
    private lateinit var reportActions: LinearLayout
    private lateinit var reportStatus: TextView
    private lateinit var prefs: SharedPreferences
    private lateinit var errorStore: ErrorReportStore
    private var latestReport: ErrorReport? = null
    private data class PendingSdl(
        val program: String,
        val markerFile: File,
        val crashRuntimeEnabled: Boolean,
        val buildLogs: String,
    )
    private var pendingSdl: PendingSdl? = null
    private val runner by lazy { Runner(this) }
    private val uiHandler = Handler(Looper.getMainLooper())
    private val highlightTask = Runnable { Highlighter.apply(editor.text) }

    private data class OpenDocument(
        val name: String,
        var content: String,
        var dirty: Boolean = false,
        var cursorPosition: Int = 0,
    )

    private val openDocuments = mutableListOf<OpenDocument>()
    private var activeDocumentIndex = 0
    private var suppressEditorChanges = false

    private var currentName = "main.cpp"
    private var dirty = false
    @Volatile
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
        const val ID_REPORTS = 11
        const val ID_CLOSE_TAB = 12
        const val REQ_SDL = 3
        const val PREF_OPEN_FILES = "open_files"
        const val PENDING_SDL_PROGRAM = "pending_sdl_program"
        const val PENDING_SDL_MARKER = "pending_sdl_marker"
        const val PENDING_SDL_INSTRUMENTED = "pending_sdl_instrumented"
        const val MAX_OUTPUT = 200_000
        const val MAX_IMPORT_BYTES = 2 * 1024 * 1024

        const val TEMPLATE = """#include <iostream>
#include <vector>
#include <string>

int main() {
    std::vector<std::string> names = {"Android", "clang", "C++"};
    for (const auto& n : names) {
        std::cout << "Hello, " << n << "!" << std::endl;
    }
    return 0;
}
"""
        const val SDL_TEMPLATE = """#include <SDL3/SDL.h>
#include <SDL3/SDL_main.h>

// Touch or drag on the screen to move the square. Logs: SDL_Log (view with logcat).
int main(int argc, char* argv[]) {
    if (!SDL_Init(SDL_INIT_VIDEO)) {
        SDL_Log("SDL_Init failed: %s", SDL_GetError());
        return 1;
    }

    SDL_Window* window = nullptr;
    SDL_Renderer* renderer = nullptr;
    if (!SDL_CreateWindowAndRenderer("CCC SDL3", 0, 0, SDL_WINDOW_FULLSCREEN, &window, &renderer)) {
        SDL_Log("Window creation failed: %s", SDL_GetError());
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
            this.text = "CCC encountered a startup error. Take a screenshot or copy this text and send it to the developer:\n\n$text"
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            textSize = 12f
        }
        setContentView(ScrollView(this).apply { addView(tv) })
    }

    private fun init() {
        prefs = getSharedPreferences("ccc", MODE_PRIVATE)
        errorStore = ErrorReportStore(this)
        errorStore.cleanup()
        buildUi()

        currentName = safeName(prefs.getString("current", "main.cpp") ?: "main.cpp")
        val savedNames = prefs.getStringSet(PREF_OPEN_FILES, null)
            ?.map { safeName(it) }
            ?.distinct()
            .orEmpty()
        val names = (savedNames + currentName).distinct()
        openDocuments.clear()
        val unreadable = ArrayList<String>()
        for (name in names) {
            val file = File(projects, name)
            if (file.isFile) {
                try {
                    openDocuments += OpenDocument(name, file.readText())
                } catch (e: java.io.IOException) {
                    // Skip the unreadable file rather than failing the whole startup.
                    unreadable += "$name: ${e.message}"
                }
            } else if (name == currentName) {
                openDocuments += OpenDocument(name, TEMPLATE, dirty = true)
            }
        }
        if (openDocuments.isEmpty()) {
            openDocuments += OpenDocument(currentName, TEMPLATE, dirty = true)
        }
        activeDocumentIndex = openDocuments.indexOfFirst { it.name == currentName }.let { if (it >= 0) it else 0 }
        currentName = openDocuments[activeDocumentIndex].name
        dirty = openDocuments[activeDocumentIndex].dirty
        suppressEditorChanges = true
        editor.setText(openDocuments[activeDocumentIndex].content)
        suppressEditorChanges = false
        refreshTabs()
        Highlighter.apply(editor.text)

        // Read the legacy one-file crash log from older CCC builds, if present.
        val legacyCrash = File(filesDir, "crash.txt")
        if (legacyCrash.isFile) {
            try {
                append("Crash log from an older version of CCC:\n" + legacyCrash.readText() + "\n")
            } catch (_: java.io.IOException) {
            }
            legacyCrash.delete()
        }
        if (unreadable.isNotEmpty()) {
            append("Could not open these files (they were left untouched on disk):\n" + unreadable.joinToString("\n") + "\n")
        }
        errorStore.list().firstOrNull()?.let { showReport(it) }
        if (!Toolchain.isInstalled(this)) {
            append("Clang is not installed. Open the ⋮ menu → \"Install toolchain\" to download it (requires an Internet connection; one-time setup).\n")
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

        tabsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            setBackgroundColor(0xFF252526.toInt())
        }
        tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xFF252526.toInt())
            addView(tabsContainer, ViewGroup.LayoutParams(-2, -2))
        }
        val tabsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF252526.toInt())
            addView(tabsScroll, LinearLayout.LayoutParams(0, dp(40), 1f))
            addView(ImageButton(this@MainActivity).apply {
                setImageResource(R.drawable.ic_folder)
                contentDescription = "File management"
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { showFileManagementMenu(this) }
            }, LinearLayout.LayoutParams(dp(48), dp(40)))
        }
        root.addView(tabsBar, LinearLayout.LayoutParams(-1, dp(40)))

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
                    if (!suppressEditorChanges) {
                        val document = openDocuments.getOrNull(activeDocumentIndex)
                        if (document != null) {
                            document.content = s?.toString().orEmpty()
                            document.cursorPosition = editor.selectionStart.coerceAtLeast(0)
                            if (!document.dirty) {
                                document.dirty = true
                                dirty = true
                                refreshTabs()
                            }
                        } else {
                            dirty = true
                            refreshTabs()
                        }
                    }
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
            hint = "stdin (program input)"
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

        reportStatus = TextView(this).apply {
            setTextColor(0xFFFFB86C.toInt())
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(dp(8), dp(3), dp(4), dp(3))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        reportActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF292421.toInt())
            visibility = View.GONE
            addView(reportStatus, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(this@MainActivity).apply {
                text = "Details"
                transformationMethod = null
                setOnClickListener { latestReport?.let { showReportDetails(it) } }
            }, LinearLayout.LayoutParams(-2, dp(38)))
            addView(Button(this@MainActivity).apply {
                text = "Copy"
                transformationMethod = null
                setOnClickListener { latestReport?.let { copyReport(it) } }
            }, LinearLayout.LayoutParams(-2, dp(38)))
        }
        outputPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF111111.toInt())
            visibility = View.GONE
            addView(reportActions, LinearLayout.LayoutParams(-1, -2))
            addView(outScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        root.addView(outputPanel, LinearLayout.LayoutParams(-1, 0, 2f))

        setContentView(root)
        installKeyboardVisibilityListener(root)
    }

    private fun installKeyboardVisibilityListener(root: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            root.setOnApplyWindowInsetsListener { _, insets ->
                updateOutputForKeyboard(insets.isVisible(WindowInsets.Type.ime()))
                insets
            }
            root.requestApplyInsets()
        } else {
            val visibleFrame = Rect()
            root.viewTreeObserver.addOnGlobalLayoutListener {
                root.getWindowVisibleDisplayFrame(visibleFrame)
                val obscuredHeight = root.rootView.height - visibleFrame.bottom
                updateOutputForKeyboard(obscuredHeight > dp(150))
            }
        }
    }

    private fun updateOutputForKeyboard(keyboardVisible: Boolean) {
        if (!::outputPanel.isInitialized) return
        outputPanel.visibility = if (keyboardVisible) View.GONE else View.VISIBLE
    }

    private fun showOutputForRun() {
        if (!::outputPanel.isInitialized) return
        val inputMethod = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        inputMethod?.hideSoftInputFromWindow(editor.windowToken, 0)
        outputPanel.visibility = View.VISIBLE
    }

    private fun showFileManagementMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(Menu.NONE, ID_NEW, 0, "New file")
        popup.menu.add(Menu.NONE, ID_FILES, 1, "Saved files")
        popup.menu.add(Menu.NONE, ID_OPEN, 2, "Open files (multi-select)")
        popup.menu.add(Menu.NONE, ID_EXPORT, 3, "Export to device")
        popup.menu.add(Menu.NONE, ID_CLOSE_TAB, 4, "Close current tab")
        popup.setOnMenuItemClickListener { item -> performAction(item.itemId) }
        popup.show()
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

    private fun captureActiveDocument() {
        val document = openDocuments.getOrNull(activeDocumentIndex) ?: return
        document.content = editor.text.toString()
        document.dirty = dirty
        document.cursorPosition = editor.selectionStart.coerceIn(0, document.content.length)
    }

    private fun refreshTabs() {
        if (!::tabsContainer.isInitialized) return
        tabsContainer.removeAllViews()
        openDocuments.forEachIndexed { index, document ->
            val selected = index == activeDocumentIndex
            val tab = TextView(this).apply {
                text = document.name + if (document.dirty) " •" else ""
                setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xFFB8B8B8.toInt())
                setBackgroundColor(if (selected) 0xFF3C3C3C.toInt() else 0xFF252526.toInt())
                typeface = Typeface.MONOSPACE
                textSize = 12f
                maxLines = 1
                setPadding(dp(12), dp(8), dp(12), dp(8))
                contentDescription = document.name + if (document.dirty) ", unsaved changes" else ""
                setOnClickListener { activateDocument(index) }
                setOnLongClickListener {
                    requestCloseDocument(index)
                    true
                }
            }
            tabsContainer.addView(
                tab,
                LinearLayout.LayoutParams(-2, dp(36)).apply { marginEnd = dp(2) },
            )
        }
        if (openDocuments.isNotEmpty()) {
            tabsScroll.post {
                tabsContainer.getChildAt(activeDocumentIndex)?.let { selected ->
                    val left = selected.left
                    val right = selected.right
                    val visibleLeft = tabsScroll.scrollX
                    val visibleRight = visibleLeft + tabsScroll.width
                    when {
                        left < visibleLeft -> tabsScroll.smoothScrollTo(left, 0)
                        right > visibleRight -> tabsScroll.smoothScrollTo(right - tabsScroll.width, 0)
                    }
                }
            }
        }
    }

    private fun activateDocument(index: Int) {
        if (index !in openDocuments.indices || index == activeDocumentIndex) return
        captureActiveDocument()
        activeDocumentIndex = index
        val document = openDocuments[index]
        currentName = document.name
        dirty = document.dirty
        suppressEditorChanges = true
        editor.setText(document.content)
        editor.setSelection(document.cursorPosition.coerceIn(0, editor.text.length))
        suppressEditorChanges = false
        prefs.edit()
            .putString("current", currentName)
            .putStringSet(PREF_OPEN_FILES, openDocuments.map { it.name }.toSet())
            .apply()
        refreshTabs()
        Highlighter.apply(editor.text)
        lineNumbers.updateLineCount(editor.text)
    }

    private fun requestCloseDocument(index: Int) {
        if (index !in openDocuments.indices) return
        if (openDocuments.size == 1) {
            Toast.makeText(this, "At least one file must remain open.", Toast.LENGTH_SHORT).show()
            return
        }
        captureActiveDocument()
        val document = openDocuments[index]
        if (document.dirty) {
            AlertDialog.Builder(this)
                .setTitle("Close " + document.name + "?")
                .setMessage("This file has unsaved changes. CCC will save it before closing the tab.")
                .setPositiveButton("Save and close") { _, _ -> closeDocumentNow(index) }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            closeDocumentNow(index)
        }
    }

    private fun closeDocumentNow(index: Int) {
        if (index !in openDocuments.indices || openDocuments.size <= 1) return
        captureActiveDocument()
        val document = openDocuments[index]
        // Closing a tab never discards source text: persist its latest buffer first, and keep the
        // tab open if that fails.
        try {
            File(projects, document.name).writeText(document.content)
        } catch (e: java.io.IOException) {
            Toast.makeText(this, "Could not save ${document.name}, so it was left open: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        val wasActive = index == activeDocumentIndex
        openDocuments.removeAt(index)
        if (index < activeDocumentIndex) activeDocumentIndex--
        else if (wasActive) activeDocumentIndex = index.coerceAtMost(openDocuments.lastIndex)

        val active = openDocuments[activeDocumentIndex]
        currentName = active.name
        dirty = active.dirty
        if (wasActive) {
            suppressEditorChanges = true
            editor.setText(active.content)
            editor.setSelection(active.cursorPosition.coerceIn(0, editor.text.length))
            suppressEditorChanges = false
            Highlighter.apply(editor.text)
            lineNumbers.updateLineCount(editor.text)
        }
        prefs.edit()
            .putString("current", currentName)
            .putStringSet(PREF_OPEN_FILES, openDocuments.map { it.name }.toSet())
            .apply()
        refreshTabs()
    }

    private fun openLocalDocument(name: String, suppliedText: String? = null) {
        captureActiveDocument()
        val existingIndex = openDocuments.indexOfFirst { it.name == name }
        if (existingIndex >= 0) {
            if (suppliedText != null) {
                val document = openDocuments[existingIndex]
                File(projects, name).writeText(suppliedText)
                document.content = suppliedText
                document.dirty = false
                document.cursorPosition = 0
            }
            if (existingIndex != activeDocumentIndex) {
                activateDocument(existingIndex)
            } else if (suppliedText != null) {
                dirty = false
                suppressEditorChanges = true
                editor.setText(suppliedText)
                editor.setSelection(0)
                suppressEditorChanges = false
                refreshTabs()
                Highlighter.apply(editor.text)
                lineNumbers.updateLineCount(editor.text)
            }
            return
        }

        val file = File(projects, name)
        val content = suppliedText ?: if (file.isFile) file.readText() else TEMPLATE
        // Imported files and new templates are copied into CCC's private project folder. Write
        // before touching any state so a failed write leaves the open tabs unchanged.
        if (suppliedText != null || !file.isFile) file.writeText(content)
        val document = OpenDocument(name, content)
        openDocuments += document

        activeDocumentIndex = openDocuments.lastIndex
        currentName = document.name
        dirty = false
        suppressEditorChanges = true
        editor.setText(document.content)
        editor.setSelection(0)
        suppressEditorChanges = false
        prefs.edit()
            .putString("current", currentName)
            .putStringSet(PREF_OPEN_FILES, openDocuments.map { it.name }.toSet())
            .apply()
        refreshTabs()
        Highlighter.apply(editor.text)
        lineNumbers.updateLineCount(editor.text)
    }

    private fun uniqueImportedName(rawName: String): String {
        val base = safeName(rawName)
        fun available(candidate: String): Boolean {
            return openDocuments.none { it.name == candidate } && !File(projects, candidate).exists()
        }
        if (available(base)) return base

        val dot = base.lastIndexOf('.')
        val stem = if (dot > 0) base.substring(0, dot) else base
        val extension = if (dot > 0) base.substring(dot) else ""
        var suffix = 2
        while (suffix < 10_000) {
            val candidate = stem + "_" + suffix + extension
            if (available(candidate)) return candidate
            suffix++
        }
        return stem + "-" + System.currentTimeMillis() + extension
    }

    private fun importExternalDocument(uri: Uri) {
        val display = displayName(uri) ?: "opened.cpp"
        val name = uniqueImportedName(display)
        val stream = contentResolver.openInputStream(uri)
            ?: throw java.io.IOException("Could not read file $display")
        val bytes = stream.use { input ->
            // Bounded read: a huge or non-text file must not exhaust memory.
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                buffer.write(chunk, 0, n)
                if (buffer.size() > MAX_IMPORT_BYTES) {
                    throw java.io.IOException("$display is larger than ${MAX_IMPORT_BYTES / 1024} KB")
                }
            }
            buffer.toByteArray()
        }
        if (bytes.any { it == 0.toByte() }) throw java.io.IOException("$display does not look like a text file")
        val text = String(bytes, Charsets.UTF_8)
        // Copy into app storage so tabs remain available after the picker permission ends.
        openLocalDocument(name, text)
    }

    private fun append(s: String) {
        runOnUiThread {
            output.append(s)
            val len = output.text.length
            if (len > MAX_OUTPUT) {
                output.text = "…(truncated)…\n" + output.text.subSequence(len - MAX_OUTPUT / 2, len)
            }
            outScroll.post { outScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun showReport(report: ErrorReport) {
        latestReport = report
        if (::reportActions.isInitialized && ::reportStatus.isInitialized) {
            reportStatus.text = "${report.category.title}: ${report.program}"
            reportActions.visibility = View.VISIBLE
        }
    }

    private fun saveAndShowReport(report: ErrorReport) {
        var saveFailure: String? = null
        val saved = try {
            errorStore.save(report)
        } catch (e: Exception) {
            saveFailure = e.message ?: e.javaClass.simpleName
            report
        }
        runOnUiThread {
            showReport(saved)
            append("\n[${saved.category.title}: ${saved.message}]\n")
            if (saveFailure != null) append("[The report could not be saved to history: $saveFailure]\n")
        }
    }

    private fun copyReport(report: ErrorReport) {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("CCC error report", report.toText()))
        Toast.makeText(this, "Error report copied.", Toast.LENGTH_SHORT).show()
    }

    private fun showReportDetails(report: ErrorReport) {
        val body = TextView(this).apply {
            text = report.toText()
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val scroll = ScrollView(this).apply {
            addView(body)
            isFillViewport = true
        }
        AlertDialog.Builder(this)
            .setTitle(report.category.title)
            .setView(scroll)
            .setPositiveButton("Copy") { _, _ -> copyReport(report) }
            .setNeutralButton("Delete report") { _, _ -> deleteReport(report) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun deleteReport(report: ErrorReport) {
        errorStore.delete(report)
        val next = errorStore.list().firstOrNull()
        latestReport = next
        if (::reportActions.isInitialized) {
            if (next == null) reportActions.visibility = View.GONE else showReport(next)
        }
        Toast.makeText(this, "Error report deleted.", Toast.LENGTH_SHORT).show()
    }

    private fun showReportHistory() {
        val reports = errorStore.list()
        if (reports.isEmpty()) {
            Toast.makeText(this, "No error reports yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val formatter = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault())
        val labels = reports.map {
            "${formatter.format(java.util.Date(it.timestampMillis))} · ${it.category.title} · ${it.program}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Recent reports (${reports.size})")
            .setItems(labels) { _, index -> showReportDetails(reports[index]) }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---------------------------------------------------------------- Menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, ID_RUN, 0, "▶ Run").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, ID_FIND_REPLACE, 1, "Find & replace")
        menu.add(0, ID_TOOLCHAIN, 2, "Install toolchain")
        menu.add(0, ID_SETTINGS, 3, "Build settings")
        menu.add(0, ID_SDL_SAMPLE, 4, "SDL3 sample (graphics)")
        menu.add(0, ID_CLEAR, 5, "Clear output")
        menu.add(0, ID_REPORTS, 6, "Recent error reports")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return if (performAction(item.itemId)) true else super.onOptionsItemSelected(item)
    }

    private fun performAction(actionId: Int): Boolean {
        when (actionId) {
            ID_RUN -> if (busy) runner.stop() else runProgram()
            ID_NEW -> askNewFile()
            ID_FILES -> showFiles()
            ID_OPEN -> startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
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
            ID_CLEAR -> {
                output.text = ""
                reportActions.visibility = View.GONE
            }
            ID_REPORTS -> showReportHistory()
            ID_CLOSE_TAB -> requestCloseDocument(activeDocumentIndex)
            else -> return false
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

    /** Writes every open document. Returns false (after telling the user) if any write failed. */
    private fun save(): Boolean {
        captureActiveDocument()
        val failures = ArrayList<String>()
        for (document in openDocuments) {
            try {
                File(projects, document.name).writeText(document.content)
                document.dirty = false
            } catch (e: java.io.IOException) {
                failures += "${document.name}: ${e.message}"
            }
        }
        if (failures.isNotEmpty()) {
            Toast.makeText(this, "Could not save " + failures.joinToString("; ").take(300), Toast.LENGTH_LONG).show()
        }
        currentName = openDocuments.getOrNull(activeDocumentIndex)?.name ?: currentName
        dirty = openDocuments.getOrNull(activeDocumentIndex)?.dirty ?: false
        prefs.edit()
            .putString("current", currentName)
            .putStringSet(PREF_OPEN_FILES, openDocuments.map { it.name }.toSet())
            .apply()
        refreshTabs()
        return failures.isEmpty()
    }

    private fun load(name: String, text: String?) {
        try {
            openLocalDocument(safeName(name), text)
        } catch (e: java.io.IOException) {
            Toast.makeText(this, "Could not open $name: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun askNewFile() {
        val input = EditText(this).apply { setText("untitled.cpp") }
        AlertDialog.Builder(this)
            .setTitle("New file")
            .setView(input)
            .setPositiveButton("Create") { _, _ -> load(safeName(input.text.toString()), TEMPLATE) }
            .setNegativeButton("Cancel", null)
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
            hint = "Text to find"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            if (selectedText.isNotBlank() && !selectedText.contains("\n")) {
                setText(selectedText)
                setSelection(text.length)
            }
        }
        val replaceInput = EditText(this).apply {
            hint = "Replace with"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val caseSensitive = CheckBox(this).apply {
            text = "Match case"
            isChecked = false
        }
        val status = TextView(this).apply {
            text = "Enter text to find"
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
                status.text = "Enter text to find."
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
                status.text = "“$needle” not found."
                return false
            }
            editor.requestFocus()
            editor.setSelection(index, index + needle.length)
            val total = countMatches(content, needle, ignoreCase())
            status.text = "Match ${countMatches(content.substring(0, index + needle.length), needle, ignoreCase())}/$total" +
                if (wrapped) " · Wrapped to beginning" else ""
            return true
        }

        fun findPrevious(): Boolean {
            val needle = query()
            if (needle.isEmpty()) {
                status.text = "Enter text to find."
                return false
            }
            val content = editor.text.toString()
            val a = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
            val b = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
            var index = content.lastIndexOf(needle, a - 1, ignoreCase())
            val wrapped = index < 0
            if (wrapped) index = content.lastIndexOf(needle, content.length - needle.length, ignoreCase())
            if (index < 0) {
                status.text = "“$needle” not found."
                return false
            }
            editor.requestFocus()
            editor.setSelection(index, index + needle.length)
            val total = countMatches(content, needle, ignoreCase())
            val before = content.substring(0, index)
            val position = countMatches(before, needle, ignoreCase()) + 1
            status.text = "Match $position/$total" + if (wrapped) " · Wrapped to end" else ""
            return true
        }

        fun replaceCurrent() {
            val needle = query()
            if (needle.isEmpty()) {
                status.text = "Enter text to find."
                return
            }
            val a = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
            val b = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
            val content = editor.text.toString()
            val selectedIsMatch = b > a && content.regionMatches(
                a, needle, 0, needle.length, ignoreCase(),
            )
            if (!selectedIsMatch) {
                if (findNext()) status.text = "Match selected. Tap “Replace” again to replace it."
                return
            }

            val replacement = replaceInput.text.toString()
            editor.text.replace(a, b, replacement)
            val cursor = (a + replacement.length).coerceIn(0, editor.text.length)
            editor.setSelection(cursor)
            val remaining = countMatches(editor.text.toString(), needle, ignoreCase())
            if (remaining > 0) findNext()
            status.text = "Replaced 1 match · $remaining remaining"
        }

        fun replaceAll() {
            val needle = query()
            if (needle.isEmpty()) {
                status.text = "Enter text to find."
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
                status.text = "“$needle” not found."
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
            status.text = "Replaced all: ${positions.size} matches"
        }

        panel.addView(
            buttonRow(
                "Find previous" to { findPrevious() },
                "Find next" to { findNext() },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )
        panel.addView(
            buttonRow(
                "Replace" to { replaceCurrent() },
                "Replace all" to { replaceAll() },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )

        AlertDialog.Builder(this)
            .setTitle("Find & replace")
            .setView(panel)
            .setNegativeButton("Close", null)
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
        if (dirty || openDocuments.any { it.dirty }) save()
        val files = projects.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
        if (files.isEmpty()) {
            Toast.makeText(this, "No saved files yet.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Saved files")
            .setItems(files.map { it.name }.toTypedArray()) { _, i -> load(files[i].name, null) }
            .setNegativeButton("Close", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SDL) {
            finishSdlRun(resultCode, data)
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        try {
            when (requestCode) {
                REQ_OPEN -> {
                    val selected = ArrayList<Uri>()
                    data.clipData?.let { clip ->
                        for (i in 0 until clip.itemCount) {
                            selected.add(clip.getItemAt(i).uri)
                        }
                    }
                    if (selected.isEmpty()) data.data?.let { selected.add(it) }
                    if (selected.isEmpty()) return

                    var opened = 0
                    val failures = ArrayList<String>()
                    for (uri in selected.distinct()) {
                        try {
                            importExternalDocument(uri)
                            opened++
                        } catch (e: Exception) {
                            failures += (displayName(uri) ?: uri.lastPathSegment.orEmpty()) + ": " + e.message
                        }
                    }
                    if (opened > 0) {
                        Toast.makeText(this, "Opened " + opened + " file(s) in CCC.", Toast.LENGTH_SHORT).show()
                    }
                    if (failures.isNotEmpty()) {
                        AlertDialog.Builder(this)
                            .setTitle("Could not open " + failures.size + " file(s)")
                            .setMessage(failures.joinToString("\n").take(4000))
                            .setPositiveButton("Close", null)
                            .show()
                    }
                }
                REQ_EXPORT -> {
                    val uri = data.data ?: return
                    captureActiveDocument()
                    val out = contentResolver.openOutputStream(uri, "wt")
                        ?: throw java.io.IOException("The selected location could not be opened for writing")
                    out.bufferedWriter().use { it.write(editor.text.toString()) }
                    Toast.makeText(this, "File exported.", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Error: " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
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
            var installed = false
            try {
                Toolchain.install(this, url()) { append(it) }
                installed = true
            } catch (e: Exception) {
                append("Toolchain installation failed: ${e.message ?: e.javaClass.simpleName}\n")
            } finally {
                busy = false
            }
            if (installed) runOnUiThread { then?.invoke() }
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
        val fUrl = field("Toolchain package URL (.zip)", url())
        val fFlags = field("Compiler flags", flags())
        val fTime = field("Execution time limit (seconds)", timeout().toString())
        AlertDialog.Builder(this)
            .setTitle("Build settings")
            .setView(lay)
            .setPositiveButton("Save") { _, _ ->
                val newUrl = fUrl.text.toString().trim().ifEmpty { Toolchain.DEFAULT_URL }
                val newTimeout = fTime.text.toString().trim().toLongOrNull()?.takeIf { it in 1..3600 }
                val problems = ArrayList<String>()
                val prefEditor = prefs.edit().putString("flags", fFlags.text.toString())
                if (newUrl.startsWith("https://") || newUrl.startsWith("http://")) {
                    prefEditor.putString("url", newUrl)
                } else {
                    problems += "toolchain URL must start with https://"
                }
                if (newTimeout != null) {
                    prefEditor.putLong("timeout", newTimeout)
                } else {
                    problems += "time limit must be a whole number from 1 to 3600"
                }
                prefEditor.apply()
                if (problems.isNotEmpty()) {
                    Toast.makeText(
                        this,
                        "Saved, but kept the previous value: " + problems.joinToString("; "),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- Build & run

    private fun runProgram() {
        if (!Toolchain.isInstalled(this)) {
            AlertDialog.Builder(this)
                .setTitle("Clang is not installed")
                .setMessage("Download the compiler now? (one-time download; Internet required)")
                .setPositiveButton("Download") { _, _ -> installToolchain { runProgram() } }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        if (!save()) return
        val src = File(projects, currentName)
        val stdin = stdinBox.text.toString()
        val flags = flags()
        val limit = timeout()
        val sdl = Sdl.isSdlSource(editor.text.toString())
        if (sdl && !Sdl.hasLib(this)) {
            output.text = "This APK does not include SDL3 (libSDL3.so is missing). Install the latest APK.\n"
            showOutputForRun()
            return
        }
        showOutputForRun()
        output.text = ""
        reportActions.visibility = View.GONE
        busy = true
        thread {
            try {
                val build = runner.build(src, flags, sdl) { append(it) }
                val bin = build.binary
                if (bin == null) {
                    val category = when {
                        build.command.timedOut -> ErrorCategory.TIMEOUT
                        build.command.manuallyStopped -> ErrorCategory.STOPPED
                        else -> ErrorCategory.COMPILATION_ERROR
                    }
                    val errors = build.diagnostics.count { it.isError }
                    val warnings = build.diagnostics.count { it.severity == "warning" }
                    val firstError = build.diagnostics.firstOrNull { it.isError }
                    val message = when {
                        build.command.timedOut -> "Clang exceeded its 120-second build limit."
                        build.command.manuallyStopped -> "Compilation was manually stopped."
                        build.command.launchError != null -> "The build could not start: ${build.command.launchError}"
                        firstError != null -> "${errors} compile error(s), ${warnings} warning(s). ${firstError.message}"
                        build.command.exitCode == 0 -> "Clang exited normally but produced no executable."
                        else -> "Clang failed with exit code ${build.command.exitCode ?: "unknown"}."
                    }
                    val diagnostics = build.diagnostics.joinToString("\n") {
                        "${it.file}:${it.line}:${it.column}: ${it.severity}: ${it.message}"
                    }
                    val report = ErrorReportStore.newReport(
                        context = this,
                        category = category,
                        program = currentName,
                        stage = "compile",
                        message = message,
                        exitCode = build.command.exitCode,
                        logs = build.command.logs() + "\n=== parsed diagnostics ===\n" + diagnostics,
                    )
                    saveAndShowReport(report)
                } else {
                    val warningCount = build.diagnostics.count { it.severity == "warning" }
                    if (warningCount > 0) append("[Clang: $warningCount warning(s); see the full output above]\n")
                    if (sdl) {
                        append("[Starting SDL3 in the separate :sdl process. Press Back to exit; SDL_Log is available in logcat.]\n")
                        val marker = File(cacheDir, "ccc-sdl-${System.currentTimeMillis()}-${Thread.currentThread().id}.marker")
                        marker.delete()
                        runOnUiThread { launchSdl(bin, marker, build.crashRuntimeEnabled, build.command.logs()) }
                    } else {
                        val run = runner.run(bin, stdin, limit) { append(it) }
                        val category = run.category
                        if (category != null) {
                            val message = when (category) {
                                ErrorCategory.NATIVE_CRASH -> "The process terminated after ${signalName(run.marker?.signal ?: -1)}."
                                ErrorCategory.UNHANDLED_EXCEPTION -> "Uncaught C++ exception: ${run.marker?.detail.orEmpty()}"
                                ErrorCategory.TERMINATE -> run.marker?.detail ?: "std::terminate() was called."
                                ErrorCategory.TIMEOUT -> "The program exceeded the configured ${limit}-second execution limit."
                                ErrorCategory.STOPPED -> "The program was stopped by the user."
                                else -> run.command.launchError?.let { "The program could not be started: $it" }
                                    ?: "Program exited with status ${run.command.exitCode ?: "unknown"}."
                            }
                            val report = ErrorReportStore.newReport(
                                context = this,
                                category = category,
                                program = currentName,
                                stage = "run",
                                message = message,
                                exitCode = run.command.exitCode,
                                signal = run.marker?.signal,
                                logs = build.command.logs() + "\n=== program output ===\n" + run.command.logs(),
                            )
                            saveAndShowReport(report)
                        }
                    }
                }
            } catch (e: Exception) {
                val report = ErrorReportStore.newReport(
                    context = this,
                    category = ErrorCategory.RUNTIME_ERROR,
                    program = currentName,
                    stage = "CCC runner",
                    message = e.message ?: e.javaClass.simpleName,
                    stackTrace = App.stackTrace(e),
                )
                saveAndShowReport(report)
                append("Error: ${e.message ?: e.javaClass.simpleName}\n")
            } finally {
                busy = false
            }
        }
    }

    private fun launchSdl(lib: File, marker: File, crashRuntimeEnabled: Boolean, buildLogs: String) {
        pendingSdl = PendingSdl(currentName, marker, crashRuntimeEnabled, buildLogs)
        // Keep the result correlation outside the Activity instance so Android can
        // recreate MainActivity while the isolated :sdl process is still running.
        prefs.edit()
            .putString(PENDING_SDL_PROGRAM, currentName)
            .putString(PENDING_SDL_MARKER, marker.absolutePath)
            .putBoolean(PENDING_SDL_INSTRUMENTED, crashRuntimeEnabled)
            .apply()
        try {
            startActivityForResult(
                Intent(this, SDLAppActivity::class.java)
                    .putExtra("lib", lib.path)
                    .putExtra("cxx", File(Toolchain.usr(this), "lib/libc++_shared.so").path)
                    .putExtra("crashMarker", marker.absolutePath),
                REQ_SDL,
            )
        } catch (e: Exception) {
            pendingSdl = null
            clearPendingSdl()
            val report = ErrorReportStore.newReport(
                context = this,
                category = ErrorCategory.RUNTIME_ERROR,
                program = currentName,
                stage = "SDL launch",
                message = e.message ?: "Could not launch SDL activity.",
                logs = buildLogs,
            )
            saveAndShowReport(report)
        }
    }

    private fun restorePendingSdl(): PendingSdl? {
        val program = prefs.getString(PENDING_SDL_PROGRAM, null) ?: return null
        val markerPath = prefs.getString(PENDING_SDL_MARKER, null) ?: return null
        return PendingSdl(
            program = program,
            markerFile = File(markerPath),
            crashRuntimeEnabled = prefs.getBoolean(PENDING_SDL_INSTRUMENTED, false),
            buildLogs = "",
        )
    }

    private fun clearPendingSdl() {
        prefs.edit()
            .remove(PENDING_SDL_PROGRAM)
            .remove(PENDING_SDL_MARKER)
            .remove(PENDING_SDL_INSTRUMENTED)
            .apply()
    }

    private fun finishSdlRun(resultCode: Int, data: Intent?) {
        val pending = pendingSdl ?: restorePendingSdl() ?: return
        pendingSdl = null
        clearPendingSdl()
        val marker = CrashMarker.read(pending.markerFile)
        pending.markerFile.delete()
        if (marker != null) {
            val category = when (marker.kind) {
                "UNHANDLED_EXCEPTION" -> ErrorCategory.UNHANDLED_EXCEPTION
                "TERMINATE" -> ErrorCategory.TERMINATE
                "LOAD_ERROR" -> ErrorCategory.RUNTIME_ERROR
                "SIGNAL" -> ErrorCategory.NATIVE_CRASH
                else -> ErrorCategory.NATIVE_CRASH
            }
            val message = when (category) {
                ErrorCategory.UNHANDLED_EXCEPTION -> "Uncaught C++ exception in SDL process: ${marker.detail}"
                ErrorCategory.TERMINATE -> marker.detail
                ErrorCategory.RUNTIME_ERROR -> "The program's shared library could not be loaded: ${marker.detail}"
                else -> "SDL process received ${signalName(marker.signal ?: -1)}."
            }
            saveAndShowReport(ErrorReportStore.newReport(
                context = this,
                category = category,
                program = pending.program,
                stage = "SDL :sdl process",
                message = message,
                signal = marker.signal,
                logs = pending.buildLogs +
                    "\nCrash marker: ${marker.kind} ${marker.detail}\n" +
                    "SDL_Log is written to Android logcat; stock Android may restrict CCC from reading it.",
            ))
        } else {
            val reason = data?.getStringExtra("ccc_sdl_exit")
            if (resultCode != RESULT_OK && reason != "back") {
                saveAndShowReport(ErrorReportStore.newReport(
                    context = this,
                    category = ErrorCategory.SDL_PROCESS_LOST,
                    program = pending.program,
                    stage = "SDL :sdl process",
                    message = "The SDL Activity returned without a normal result and no native crash marker was available.",
                    logs = pending.buildLogs +
                        "\nNo native marker was captured. The crash runtime was " +
                        (if (pending.crashRuntimeEnabled) "linked, but the marker may have been unavailable." else "not available for this build.") +
                        "\nSDL_Log is written to Android logcat and may not be readable by CCC.",
                ))
            } else {
                append(if (reason == "back") "[SDL3 closed with Back.]\n" else "[SDL3 exited normally.]\n")
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (dirty || openDocuments.any { it.dirty }) save()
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
            val count = 1 + (text?.count { it == '\n' } ?: 0)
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
            val maxLine = 1 + text.count { it == '\n' }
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
                    val newline = text.indexOf('\n', lineStart)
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
