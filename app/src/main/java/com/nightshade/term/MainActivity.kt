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

    // Внешние репозитории (базовые URL без завершающего слэша)
    private val repoUrls = mutableListOf(
        "https://packages.termux.dev/apt/termux-main",
        "https://mirrors.tuna.tsinghua.edu.cn/termux/termux-packages-24",
        "https://mirror.iscas.ac.cn/termux/termux-packages-24"
    )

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
                "Repo commands: repo-list, repo-add <url>, pkg-install <pkg>\n" +
                "Run commands: runpy, runc, runcpp, runjava, runjs, lang-help\n\n"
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
        addQuickBtn("SETUP PY") { installPackageFromRepos("python") }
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

        if (trimmed == "repo-list") {
            val sb = StringBuilder("\n[Repositories]\n")
            repoUrls.forEachIndexed { i, url -> sb.append("  ${i + 1}. $url\n") }
            sb.append("\n")
            appendLog(sb.toString())
            return
        }

        if (trimmed.startsWith("repo-add ")) {
            val newRepo = trimmed.removePrefix("repo-add ").trim().trimEnd('/')
            if (newRepo.isNotEmpty()) {
                repoUrls.add(0, newRepo)
                appendLog("\n[Repo] Added: $newRepo\n")
            }
            return
        }

        if (trimmed.startsWith("pkg-install ")) {
            val pkgName = trimmed.removePrefix("pkg-install ").trim()
            if (pkgName.isNotEmpty()) {
                installPackageFromRepos(pkgName)
            }
            return
        }

        if (trimmed == "lang-help") {
            appendLog(
                "\n[Commands]\n" +
                "  repo-list            - list external repositories\n" +
                "  repo-add <url>       - add external repository\n" +
                "  pkg-install <name>   - download & unpack package from repos\n" +
                "  runpy <file.py>      - run Python script\n" +
                "  runc <file.c>        - compile & run C\n" +
                "  runcpp <file.cpp>    - compile & run C++\n" +
                "  runjava <file.java>  - compile & run Java\n" +
                "  runjs <file.js>      - run JavaScript (Node)\n\n"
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

    private fun installPackageFromRepos(pkgName: String) {
        thread {
            val firstLetter = pkgName.first().lowercaseChar()
            val cacheDir = File(homeDir, "pkg_cache").apply { mkdirs() }

            for (repo in repoUrls) {
                val base = repo.trimEnd('/')
                val packagesIndexUrl = "$base/dists/stable/main/binary-aarch64/Packages"
                appendLog("\n[Repo] Checking $base for '$pkgName'...\n")

                var debFile: File? = null
                try {
                    val indexText = downloadText(packagesIndexUrl)
                    val filenameLine = indexText.lineSequence()
                        .dropWhile { it != "Package: $pkgName" }
                        .takeWhile { it.isNotEmpty() }
                        .firstOrNull { it.startsWith("Filename: ") }

                    if (filenameLine != null) {
                        val relPath = filenameLine.removePrefix("Filename: ").trim()
                        val debUrl = "$base/$relPath"
                        val outDeb = File(cacheDir, relPath.substringAfterLast("/"))
                        appendLog("[Repo] Downloading $debUrl...\n")
                        downloadToFile(debUrl, outDeb)
                        debFile = outDeb
                    }
                } catch (e: Exception) {
                    appendLog("[Repo] Index/download skip (${e.javaClass.simpleName}): ${e.message}\n")
                }

                // Резервный прямой путь в пуле репозитория, если Packages не распарсился
                if (debFile == null) {
                    val fallbackCandidates = listOf(
                        "$base/pool/main/$firstLetter/$pkgName/${pkgName}_aarch64.deb",
                        "$base/pool/main/$firstLetter/$pkgName/$pkgName.tar.gz"
                    )
                    for (cand in fallbackCandidates) {
                        try {
                            val outFile = File(cacheDir, cand.substringAfterLast("/"))
                            downloadToFile(cand, outFile)
                            debFile = outFile
                            break
                        } catch (_: Exception) {
                        }
                    }
                }

                if (debFile != null && debFile.exists() && debFile.length() > 0) {
                    unpackArchiveToPrefix(debFile, cacheDir)
                    return@thread
                }
            }

            appendLog("[Repo] Package '$pkgName' not found in configured repos. Use 'repo-add <url>' to add another repo.\n")
        }
    }

    private fun unpackArchiveToPrefix(archiveFile: File, workDir: File) {
        try {
            appendLog("[Repo] Unpacking ${archiveFile.name} into ${prefixDir.absolutePath}...\n")
            if (archiveFile.name.endsWith(".deb")) {
                // Извлекаем data.tar.* из .deb (ar-архива) и распаковываем в $PREFIX
                val arProc = ProcessBuilder(
                    "/system/bin/sh", "-c",
                    "cd '${workDir.absolutePath}' && ar -x '${archiveFile.absolutePath}' 2>/dev/null || true"
                ).redirectErrorStream(true).start()
                arProc.waitFor()

                val dataTar = workDir.listFiles()?.firstOrNull { it.name.startsWith("data.tar.") }
                if (dataTar != null) {
                    val tarFlags = when {
                        dataTar.name.endsWith(".xz") -> "-xJf"
                        dataTar.name.endsWith(".gz") -> "-xzf"
                        dataTar.name.endsWith(".zst") -> "--zstd -xf"
                        else -> "-xf"
                    }
                    val untar = ProcessBuilder(
                        "/system/bin/sh", "-c",
                        "tar $tarFlags '${dataTar.absolutePath}' -C '${prefixDir.absolutePath}' --strip-components=2 2>/dev/null || " +
                        "tar $tarFlags '${dataTar.absolutePath}' -C '${prefixDir.absolutePath}' 2>/dev/null"
                    ).redirectErrorStream(true).start()
                    untar.waitFor()
                }
            } else if (archiveFile.name.endsWith(".tar.gz") || archiveFile.name.endsWith(".tgz")) {
                ProcessBuilder(
                    "/system/bin/tar", "-xzf", archiveFile.absolutePath, "-C", prefixDir.absolutePath
                ).redirectErrorStream(true).start().waitFor()
            }

            ProcessBuilder(
                "/system/bin/chmod", "-R", "755", File(prefixDir, "bin").absolutePath
            ).start().waitFor()

            appendLog("[Repo] Installed ${archiveFile.name}!\n")
        } catch (e: Exception) {
            appendLog("[Repo] Unpack error: ${e.message}\n")
        }
    }

    private fun downloadText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("User-Agent", "NightShade-Term")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw RuntimeException("HTTP $code")
        }
        return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.also { conn.disconnect() }
    }

    private fun downloadToFile(urlStr: String, outFile: File) {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("User-Agent", "NightShade-Term")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw RuntimeException("HTTP $code")
        }
        conn.inputStream.use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output)
            }
        }
        conn.disconnect()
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
