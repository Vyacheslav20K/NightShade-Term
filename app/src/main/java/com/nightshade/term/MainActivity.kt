package com.nightshade.term

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    companion object {
        init {
            System.loadLibrary("pty")
        }
    }

    private external fun createSubprocess(cmd: String, homeDir: String, prefixDir: String): IntArray

    private lateinit var outputView: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var inputField: EditText
    private lateinit var homeDir: File
    private lateinit var prefixDir: File
    private var ptyOut: FileOutputStream? = null

    private val defaultBootstrapUrl =
        "https://github.com/Vyacheslav20K/NightShade-Term/releases/download/v1.0/python-android-arm64.tar.gz"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        homeDir = File(filesDir, "home").apply { mkdirs() }
        prefixDir = File(filesDir, "usr").apply { mkdirs() }
        File(prefixDir, "bin").mkdirs()

        val bgBlack = Color.parseColor("#0D0A14")
        val barPurple = Color.parseColor("#1B122B")
        val accentPurple = Color.parseColor("#BB86FC")
        val textLight = Color.parseColor("#EDE7F6")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgBlack)
        }

        val header = TextView(this).apply {
            text = "  ${getString(R.string.app_name)}  |  ~/"
            setTextColor(accentPurple)
            setBackgroundColor(barPurple)
            typeface = Typeface.MONOSPACE
            textSize = 14f
            setPadding(16, 20, 16, 20)
        }
        root.addView(header)

        scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        outputView = TextView(this).apply {
            setTextColor(textLight)
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setPadding(20, 20, 20, 20)
            setTextIsSelectable(true)
            text = "Welcome to ${getString(R.string.app_name)}!\n" +
                "Type 'lang-help' for runpy/runc/runcpp/runjava/runjs.\n" +
                "Type 'setup-py' or 'setup-py <url>' to install Python.\n\n"
        }
        scrollView.addView(outputView)
        root.addView(scrollView)

        val quickBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(barPurple)
        }

        fun addQuickBtn(label: String, onClick: () -> Unit) {
            val btn = Button(this).apply {
                text = label
                setTextColor(accentPurple)
                setBackgroundColor(Color.TRANSPARENT)
                typeface = Typeface.MONOSPACE
                setOnClickListener { onClick() }
            }
            quickBar.addView(btn)
        }

        addQuickBtn("CTRL+C") { sendRaw(byteArrayOf(3)) }
        addQuickBtn("TAB") { sendRaw(byteArrayOf(9)) }
        addQuickBtn("CLEAR") { outputView.text = "" }
        addQuickBtn("SETUP PY") { installPythonBootstrap(defaultBootstrapUrl) }
        root.addView(quickBar)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#140E20"))
            setPadding(16, 8, 16, 8)
        }

        val promptSign = TextView(this).apply {
            text = "$ "
            setTextColor(accentPurple)
            typeface = Typeface.MONOSPACE
            textSize = 15f
        }

        inputField = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#7E6B9E"))
            hint = "Enter command..."
            typeface = Typeface.MONOSPACE
            textSize = 14f
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
        }

        val runBtn = Button(this).apply {
            text = "RUN"
            setTextColor(bgBlack)
            setBackgroundColor(accentPurple)
            setOnClickListener { executeInput() }
        }

        inputField.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEND ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                executeInput()
                true
            } else false
        }

        inputRow.addView(promptSign)
        inputRow.addView(inputField)
        inputRow.addView(runBtn)
        root.addView(inputRow)

        setContentView(root)

        val res = createSubprocess("/system/bin/sh", homeDir.absolutePath, prefixDir.absolutePath)
        val masterFd = res[0]
        val pfd = ParcelFileDescriptor.adoptFd(masterFd)
        val ptyIn = FileInputStream(pfd.fileDescriptor)
        ptyOut = FileOutputStream(pfd.fileDescriptor)

        thread(isDaemon = true) {
            val buffer = ByteArray(4096)
            while (true) {
                val read = try {
                    ptyIn.read(buffer)
                } catch (e: Exception) {
                    break
                }
                if (read <= 0) break
                val chunk = String(buffer, 0, read, Charsets.UTF_8)
                    .replace(Regex("\u001B\\[[;\\d]*[A-Za-z]"), "")
                runOnUiThread {
                    outputView.append(chunk)
                    scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
                }
            }
        }
    }

    private fun executeInput() {
        val raw = inputField.text.toString()
        inputField.text.clear()
        val trimmed = raw.trim()

        if (trimmed == "setup-py") {
            installPythonBootstrap(defaultBootstrapUrl)
            return
        }

        if (trimmed.startsWith("setup-py ")) {
            val customUrl = trimmed.removePrefix("setup-py ").trim()
            if (customUrl.isNotEmpty()) {
                installPythonBootstrap(customUrl)
            } else {
                appendLog("[NightShade Term] Usage: setup-py <direct_url_to_tar_gz>\n")
            }
            return
        }

        if (trimmed == "lang-help") {
            appendLog(
                "\n[Runner Commands]\n" +
                "  setup-py [url]      - download & extract Python runtime\n" +
                "  runpy <file.py>     - run Python script\n" +
                "  runc <file.c>       - compile & run C\n" +
                "  runcpp <file.cpp>   - compile & run C++\n" +
                "  runjava <file.java> - compile & run Java\n" +
                "  runjs <file.js>     - run JavaScript (Node)\n\n"
            )
            return
        }

        val mappedCommand = when {
            trimmed.startsWith("runpy ") -> {
                val target = trimmed.removePrefix("runpy ").trim()
                "python3 \"$target\""
            }
            trimmed.startsWith("runc ") -> {
                val target = trimmed.removePrefix("runc ").trim()
                val cc = "\$(command -v clang || command -v gcc)"
                "$cc \"$target\" -O2 -lm -o /tmp/c_bin && /tmp/c_bin"
            }
            trimmed.startsWith("runcpp ") -> {
                val target = trimmed.removePrefix("runcpp ").trim()
                val cxx = "\$(command -v clang++ || command -v g++)"
                "$cxx \"$target\" -std=c++20 -O2 -o /tmp/cpp_bin && /tmp/cpp_bin"
            }
            trimmed.startsWith("runjava ") -> {
                val target = trimmed.removePrefix("runjava ").trim()
                val baseName = target.substringAfterLast("/").substringBeforeLast(".")
                val dirPath = if (target.contains("/")) target.substringBeforeLast("/") else "."
                "javac -d /tmp/java_out \"$target\" && java -cp /tmp/java_out:\"$dirPath\" \"$baseName\""
            }
            trimmed.startsWith("runjs ") -> {
                val target = trimmed.removePrefix("runjs ").trim()
                "node \"$target\""
            }
            else -> raw
        }

        sendRaw((mappedCommand + "\n").toByteArray(Charsets.UTF_8))
    }

    private fun installPythonBootstrap(bootstrapUrl: String) {
        val archiveFile = File(homeDir, "python_bootstrap.tar.gz")

        appendLog("\n[NightShade Term] Downloading from:\n$bootstrapUrl\n")
        thread {
            try {
                val conn = (URL(bootstrapUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "NightShade-Term")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw RuntimeException("HTTP $code (${conn.responseMessage})")
                }

                conn.inputStream.use { input ->
                    FileOutputStream(archiveFile).use { output ->
                        input.copyTo(output)
                    }
                }
                conn.disconnect()

                appendLog("[NightShade Term] Extracting runtime to ${prefixDir.absolutePath}...\n")
                val proc = ProcessBuilder(
                    "/system/bin/tar", "-xzf", archiveFile.absolutePath, "-C", prefixDir.absolutePath
                ).redirectErrorStream(true).start()
                val exitCode = proc.waitFor()
                if (exitCode != 0) {
                    throw RuntimeException("tar exited with code $exitCode")
                }

                ProcessBuilder("/system/bin/chmod", "-R", "755", File(prefixDir, "bin").absolutePath)
                    .start().waitFor()
                archiveFile.delete()

                appendLog("[NightShade Term] Ready! Try: python3 -m pip install aiogram discord.py\n")
            } catch (e: Exception) {
                appendLog("[NightShade Term] Error (${e.javaClass.simpleName}): ${e.message}\n")
            }
        }
    }

    private fun appendLog(text: String) {
        runOnUiThread {
            outputView.append(text)
            scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun sendRaw(bytes: ByteArray) {
        thread {
            try {
                ptyOut?.write(bytes)
                ptyOut?.flush()
            } catch (_: Exception) {
            }
        }
    }
}
