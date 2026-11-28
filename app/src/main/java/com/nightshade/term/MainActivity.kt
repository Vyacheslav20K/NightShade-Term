package com.nightshade.term

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    companion object {
        init {
            System.loadLibrary("pty")
        }
    }

    private external fun createSubprocess(cmd: String, homeDir: String, prefixDir: String): IntArray

    private data class TaskTab(
        var title: String,
        val log: StringBuilder = StringBuilder(),
        var currentDir: String = ""
    )

    private data class RepoPackageInfo(
        val name: String,
        val filename: String,
        val depends: List<String>
    )

    private lateinit var headerView: TextView
    private lateinit var outputView: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var inputField: EditText
    private lateinit var tabContainer: LinearLayout
    private lateinit var homeDir: File
    private lateinit var prefixDir: File
    private var ptyOut: FileOutputStream? = null

    private val writeExecutor = Executors.newSingleThreadExecutor()
    private val watchScheduler = Executors.newSingleThreadScheduledExecutor()
    private var activeWatchTask: ScheduledFuture<*>? = null

    private val tabs = mutableListOf<TaskTab>()
    private var activeTabIndex = 0

    private val customAliases = mutableMapOf<String, String>()
    private val codeSnippets = mutableMapOf<String, String>(
        "pybot" to "import asyncio\nfrom aiogram import Bot, Dispatcher\n\nasync def main():\n    bot = Bot(token=\"PUT_TOKEN_HERE\")\n    dp = Dispatcher()\n    await dp.start_polling(bot)\n\nif __name__ == \"__main__\":\n    asyncio.run(main())\n",
        "pyhello" to "#!/usr/bin/env python3\nprint(\"Hello from NightShade Term by vyacheslav20k!\")\n"
    )
    private val envProfiles = mutableMapOf<String, Map<String, String>>()

    private val baseBootstrapPackages = listOf(
        "python",
        "python-pip",
        "ca-certificates",
        "openssl",
        "zlib",
        "libffi",
        "gdbm",
        "libandroid-posix-semaphore",
        "libandroid-support",
        "libbz2",
        "libcrypt",
        "libexpat",
        "liblzma",
        "libsqlite",
        "ncurses",
        "ncurses-ui-libs",
        "readline",
        "zstd"
    )

    private val repoUrls = mutableListOf(
        "https://packages.termux.dev/apt/termux-main",
        "https://mirrors.tuna.tsinghua.edu.cn/termux/termux-packages-24",
        "https://mirror.iscas.ac.cn/termux/termux-packages-24"
    )

    private val pyRepoUrls = mutableListOf(
        "https://pypi.org/simple",
        "https://mirrors.aliyun.com/pypi/simple",
        "https://pypi.tuna.tsinghua.edu.cn/simple"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNotificationPermissionIfNeeded()

        homeDir = File(filesDir, "home").apply { mkdirs() }
        prefixDir = File(filesDir, "usr").apply { mkdirs() }
        File(prefixDir, "bin").mkdirs()
        File(prefixDir, "lib").mkdirs()
        File(prefixDir, "tmp").mkdirs()

        val welcomeBanner =
            "Welcome to ${getString(R.string.app_name)} by vyacheslav20k\n\n" +
                "Working with packages & deps:\n" +
                "  - Install pkg + deps : pkg install <pkg1> [pkg2...] / pkg-install <pkg>\n" +
                "  - Install matching   : pkg-all <filter>\n" +
                "  - Pydroid-style py   : setup-py / SETUP PY / pip install <pkg> / py-install <pkg>\n" +
                "  - Auto py deps       : py-deps <script.py>\n" +
                "  - Repos              : repo-list, repo-add <url>, py-repo-add <url>\n\n" +
                "Files, tabs & background:\n" +
                "  - Navigation & files : cd <dir>, open <file>, append <file> <line>\n" +
                "  - Run Python (auto-fix missing libs): python main.py / runpy main.py / actpy main.py\n" +
                "  - Task tabs          : tab-new, tab-rename <name>, tab-1..9\n" +
                "  - WakeLock           : wakelock-on, wakelock-off (or notification button)\n" +
                "  - Full help          : lang-help\n\n" +
                "~ $ "

        tabs.add(
            TaskTab(
                title = "Task 1",
                log = StringBuilder(welcomeBanner),
                currentDir = homeDir.absolutePath
            )
        )

        syncSessionNotification()

        val bgBlack = Color.parseColor("#0D0A14")
        val barPurple = Color.parseColor("#1B122B")
        val tabInactive = Color.parseColor("#150E22")
        val accentPurple = Color.parseColor("#BB86FC")
        val textLight = Color.parseColor("#EDE7F6")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgBlack)
        }

        headerView = TextView(this).apply {
            setTextColor(accentPurple)
            setBackgroundColor(barPurple)
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setPadding(16, 16, 16, 12)
        }
        updateHeaderText()
        root.addView(headerView)

        val tabScroll = HorizontalScrollView(this).apply {
            setBackgroundColor(tabInactive)
        }
        tabContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(8, 4, 8, 4)
        }
        tabScroll.addView(tabContainer)
        root.addView(tabScroll)
        rebuildTabsBar(accentPurple, barPurple, tabInactive)

        scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        outputView = TextView(this).apply {
            setTextColor(textLight)
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setPadding(20, 18, 20, 18)
            setTextIsSelectable(true)
            text = currentTab().log.toString()
        }
        scrollView.addView(outputView)
        root.addView(scrollView)

        val quickBar = HorizontalScrollView(this).apply {
            setBackgroundColor(barPurple)
        }
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        fun addQuickBtn(label: String, onClick: () -> Unit) {
            val btn = Button(this).apply {
                text = label
                setTextColor(accentPurple)
                setBackgroundColor(Color.TRANSPARENT)
                typeface = Typeface.MONOSPACE
                textSize = 12f
                setOnClickListener { onClick() }
            }
            quickRow.addView(btn)
        }

        addQuickBtn("ESC") { sendRaw(byteArrayOf(27)) }
        addQuickBtn("/") { insertAtCursor("/") }
        addQuickBtn("-") { insertAtCursor("-") }
        addQuickBtn("HOME") { sendRaw("\u001B[H".toByteArray(Charsets.UTF_8)) }
        addQuickBtn("↑") { sendRaw("\u001B[A".toByteArray(Charsets.UTF_8)) }
        addQuickBtn("↓") { sendRaw("\u001B[B".toByteArray(Charsets.UTF_8)) }
        addQuickBtn("←") { sendRaw("\u001B[D".toByteArray(Charsets.UTF_8)) }
        addQuickBtn("→") { sendRaw("\u001B[C".toByteArray(Charsets.UTF_8)) }
        addQuickBtn("CTRL+C") {
            stopWatchTask()
            sendRaw(byteArrayOf(3))
        }
        addQuickBtn("TAB") { sendRaw(byteArrayOf(9)) }
        addQuickBtn("+TAB") { createNewTab() }
        addQuickBtn("SYSINFO") { printSysInfo() }
        addQuickBtn("CLEAR") {
            currentTab().log.clear()
            outputView.text = ""
        }
        addQuickBtn("SETUP PY") { setupPythonEnvironment() }
        quickBar.addView(quickRow)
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
        requestStoragePermissionsIfNeeded()

        val res = try {
            createSubprocess("/system/bin/sh", homeDir.absolutePath, prefixDir.absolutePath)
        } catch (e: Exception) {
            appendLog("[PTY] createSubprocess failed: ${e.message}\n")
            IntArray(0)
        }

        val masterFd = res.firstOrNull() ?: -1
        if (masterFd >= 0) {
            val pfd = ParcelFileDescriptor.adoptFd(masterFd)
            val ptyIn = FileInputStream(pfd.fileDescriptor)
            ptyOut = FileOutputStream(pfd.fileDescriptor)

            initShellEnvironment()

            thread(isDaemon = true) {
                val buffer = ByteArray(4096)
                while (true) {
                    val read = try {
                        ptyIn.read(buffer)
                    } catch (_: Exception) {
                        break
                    }
                    if (read <= 0) break
                    val chunk = String(buffer, 0, read, Charsets.UTF_8)
                        .replace(Regex("\u001B\\[[;\\d]*[A-Za-z]"), "")
                    appendToTab(activeTabIndex, chunk)
                }
            }
        } else {
            appendLog("[PTY] Master FD unavailable; using direct shell runner for commands.\n")
        }
    }

    private fun ensureSslAndCertifi(originTab: Int) {
        val certFile = File(prefixDir, "etc/tls/cert.pem")
        if (!certFile.exists()) {
            appendToTab(originTab, "[SSL] Warning: ${certFile.absolutePath} not found yet.\n")
            return
        }

        try {
            ProcessBuilder("/system/bin/chmod", "644", certFile.absolutePath)
                .redirectErrorStream(true)
                .start()
                .waitFor()
        } catch (_: Exception) {
            certFile.setReadable(true, false)
        }

        val vendorCertifiDir = File(prefixDir, "lib/python3.14/site-packages/pip/_vendor/certifi")
        val targetCaCert = File(vendorCertifiDir, "cacert.pem")
        try {
            if (!vendorCertifiDir.exists()) vendorCertifiDir.mkdirs()
            if (targetCaCert.exists()) targetCaCert.delete()

            val lnCode = ProcessBuilder(
                "/system/bin/ln", "-sf", certFile.absolutePath, targetCaCert.absolutePath
            ).redirectErrorStream(true).start().waitFor()

            if (lnCode != 0 || !targetCaCert.exists()) {
                certFile.copyTo(targetCaCert, overwrite = true)
            }
            appendToTab(originTab, "[SSL] cert.pem (0644) & cacert.pem linked for pip.\n")
        } catch (e: Exception) {
            try {
                certFile.copyTo(targetCaCert, overwrite = true)
            } catch (_: Exception) {
                appendToTab(originTab, "[SSL] Failed to link cacert.pem: ${e.message}\n")
            }
        }
    }

    private fun buildEnvPrefix(): String {
        val pyHome = prefixDir.absolutePath
        val certPath = "${prefixDir.absolutePath}/etc/tls/cert.pem"
        return "export HOME='${homeDir.absolutePath}' " +
            "PREFIX='${prefixDir.absolutePath}' " +
            "PYTHONHOME='$pyHome' " +
            "TMPDIR='${prefixDir.absolutePath}/tmp' " +
            "PATH='${prefixDir.absolutePath}/bin:/system/bin:/system/xbin' " +
            "LD_LIBRARY_PATH='${prefixDir.absolutePath}/lib' " +
            "SSL_CERT_FILE='$certPath' " +
            "REQUESTS_CA_BUNDLE='$certPath' " +
            "PIP_BREAK_SYSTEM_PACKAGES=1 " +
            "PYTHONUNBUFFERED=1; "
    }

    private fun buildPythonLauncherCmd(args: String): String {
        val linker = "/system/bin/linker64"
        val pyBin = findPythonBinary() ?: "${prefixDir.absolutePath}/bin/python3.14"
        return buildEnvPrefix() + "'$linker' '$pyBin' $args"
    }

    private fun buildPipLauncherCmd(pipArgs: String): String {
        return buildPythonLauncherCmd("-m pip $pipArgs")
    }

    private fun updateHeaderText() {
        val dirPath = currentTab().currentDir.ifEmpty { homeDir.absolutePath }
        val displayDir = if (dirPath == homeDir.absolutePath) "~/" else dirPath
        headerView.text = "  ${getString(R.string.app_name)} by vyacheslav20k  |  $displayDir"
    }

    private fun initShellEnvironment() {
        val envCmd = buildEnvPrefix() +
            "mkdir -p \"\$TMPDIR\"; " +
            "cd \"\$HOME\"; " +
            "alias ll='ls -la'; " +
            "alias py='/system/bin/linker64 ${prefixDir.absolutePath}/bin/python3.14'; " +
            "alias python='/system/bin/linker64 ${prefixDir.absolutePath}/bin/python3.14'; " +
            "alias python3='/system/bin/linker64 ${prefixDir.absolutePath}/bin/python3.14'\n"
        sendRaw(envCmd.toByteArray(Charsets.UTF_8))
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }

    private fun requestStoragePermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                window.decorView.post {
                    val intents = listOf(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                            data = Uri.parse("package:$packageName")
                        },
                        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                    )
                    for (intent in intents) {
                        try {
                            startActivity(intent)
                            break
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        } else {
            val needed = mutableListOf<String>()
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            if (needed.isNotEmpty()) {
                window.decorView.post {
                    ActivityCompat.requestPermissions(this, needed.toTypedArray(), 1002)
                }
            }
        }
    }

    private fun syncSessionNotification() {
        val intent = Intent(this, TermuxStyleService::class.java).apply {
            action = TermuxStyleService.ACTION_START_OR_UPDATE
            putExtra(TermuxStyleService.EXTRA_SESSION_COUNT, tabs.size)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun setWakeLockFromCommand(enable: Boolean) {
        val intent = Intent(this, TermuxStyleService::class.java).apply {
            action = TermuxStyleService.ACTION_SET_WAKELOCK
            putExtra(TermuxStyleService.EXTRA_WAKELOCK_STATE, enable)
        }
        ContextCompat.startForegroundService(this, intent)
        appendLog(if (enable) "[WakeLock] Acquired WakeLock.\n" else "[WakeLock] Released WakeLock.\n")
    }

    override fun onDestroy() {
        stopWatchTask()
        watchScheduler.shutdownNow()
        writeExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun insertAtCursor(textToInsert: String) {
        val start = inputField.selectionStart.coerceAtLeast(0)
        val end = inputField.selectionEnd.coerceAtLeast(start)
        inputField.text?.replace(start, end, textToInsert)
    }

    private fun currentTab(): TaskTab = tabs[activeTabIndex]

    private fun createNewTab() {
        val nextNum = tabs.size + 1
        tabs.add(
            TaskTab(
                title = "Task $nextNum",
                log = StringBuilder("--- Task $nextNum started by vyacheslav20k ---\n"),
                currentDir = homeDir.absolutePath
            )
        )
        syncSessionNotification()
        switchToTab(tabs.size - 1)
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        activeTabIndex = index
        val accentPurple = Color.parseColor("#BB86FC")
        val barPurple = Color.parseColor("#1B122B")
        val tabInactive = Color.parseColor("#150E22")
        rebuildTabsBar(accentPurple, barPurple, tabInactive)
        updateHeaderText()
        outputView.text = tabs[activeTabIndex].log.toString()
        scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun rebuildTabsBar(accentPurple: Int, barPurple: Int, tabInactive: Int) {
        tabContainer.removeAllViews()
        tabs.forEachIndexed { idx, tab ->
            val btn = Button(this).apply {
                text = if (idx == activeTabIndex) "[${tab.title}]" else tab.title
                setTextColor(if (idx == activeTabIndex) Color.WHITE else accentPurple)
                setBackgroundColor(if (idx == activeTabIndex) barPurple else tabInactive)
                typeface = Typeface.MONOSPACE
                textSize = 12f
                setOnClickListener { switchToTab(idx) }
            }
            tabContainer.addView(btn)
        }
        val addBtn = Button(this).apply {
            text = "+"
            setTextColor(accentPurple)
            setBackgroundColor(tabInactive)
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setOnClickListener { createNewTab() }
        }
        tabContainer.addView(addBtn)
    }

    private fun handleCdCommand(arg: String) {
        val baseDir = File(currentTab().currentDir.ifEmpty { homeDir.absolutePath })
        val target = when {
            arg.isEmpty() || arg == "~" -> homeDir
            arg.startsWith("~/") -> File(homeDir, arg.removePrefix("~/"))
            arg.startsWith("/") -> File(arg)
            else -> File(baseDir, arg)
        }
        val canonical = try {
            target.canonicalFile
        } catch (_: Exception) {
            target.absoluteFile
        }
        if (!canonical.exists()) {
            appendLog("[cd] No such directory: ${canonical.absolutePath}\n")
            return
        }
        if (!canonical.isDirectory) {
            appendLog("[cd] Not a directory: ${canonical.absolutePath}\n")
            return
        }
        currentTab().currentDir = canonical.absolutePath
        updateHeaderText()
        appendLog("[cd] ${canonical.absolutePath}\n")
        sendRaw("cd '${canonical.absolutePath}'\n".toByteArray(Charsets.UTF_8))
    }

    private fun runDirectShellCommand(command: String) {
        val originTab = activeTabIndex
        val workDir = File(currentTab().currentDir.ifEmpty { homeDir.absolutePath })
        thread {
            try {
                val fullCmd = buildEnvPrefix() + command
                val proc = ProcessBuilder("/system/bin/sh", "-c", fullCmd)
                    .directory(if (workDir.exists()) workDir else homeDir)
                    .redirectErrorStream(true)
                    .start()

                proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val clean = line!!.replace(Regex("\u001B\\[[;\\d]*[A-Za-z]"), "")
                        appendToTab(originTab, clean + "\n")
                    }
                }
                val code = proc.waitFor()
                if (code != 0) {
                    appendToTab(originTab, "[exit $code]\n")
                }
            } catch (e: Exception) {
                appendToTab(originTab, "[sh] Error: ${e.message}\n")
            }
        }
    }

    private fun setupPythonEnvironment() {
        val originTab = activeTabIndex
        appendToTab(originTab, "[PydroidMode] Preparing Python 3.14, pip, ca-certificates & pkg deps...\n")
        thread {
            val indexCache = loadAllRepoIndexes(originTab)
            downloadAndUnpackQueue(baseBootstrapPackages, indexCache, originTab)
            ensureSslAndCertifi(originTab)

            val pyBin = findPythonBinary()
            if (pyBin != null) {
                appendToTab(originTab, "[PydroidMode] Found Python binary: $pyBin (via linker64)\n")
                val verCmd = buildPythonLauncherCmd("--version")
                val pipVerCmd = buildPipLauncherCmd("--version")
                runDirectShellCommand("$verCmd && $pipVerCmd")
            } else {
                appendToTab(originTab, "[PydroidMode] python3.14 binary not found after unpacking. Check prefix contents via: ls -la '${prefixDir.absolutePath}/bin'\n")
            }
        }
    }

    private fun findPythonBinary(): String? {
        val candidates = listOf(
            File(prefixDir, "bin/python3.14"),
            File(prefixDir, "bin/python3"),
            File(prefixDir, "bin/python"),
            File(prefixDir, "files/usr/bin/python3.14")
        )
        return candidates.firstOrNull { it.exists() }?.absolutePath
    }

    private fun isPythonEnvReady(): Boolean {
        return findPythonBinary() != null &&
            File(prefixDir, "lib/python3.14/site-packages/pip").exists()
    }

    private fun handlePkgCommand(argLine: String) {
        val parts = argLine.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) {
            appendLog("[pkg] Usage: pkg install <pkg1> [pkg2...] | pkg-all <filter> | pkg clean | setup-py\n")
            return
        }
        when (parts.first()) {
            "install" -> {
                val targets = parts.drop(1)
                if (targets.isEmpty()) {
                    appendLog("[pkg] Specify package name: pkg install <package>\n")
                    return
                }
                val sysPkgs = mutableListOf<String>()
                for (pkg in targets) {
                    if (pkg.contains(".") || pkg.lowercase() in setOf("discord.py", "requests", "flask", "aiogram", "aiohttp", "numpy", "pandas")) {
                        appendLog("[pkg] '$pkg' looks like a Python package -> routing to pip/py-install...\n")
                        installPythonPackageFromRepos(pkg, null)
                    } else {
                        sysPkgs.add(pkg)
                    }
                }
                if (sysPkgs.isNotEmpty()) {
                    installPackageWithDeps(sysPkgs)
                }
            }
            "clean" -> {
                val cacheDir = File(homeDir, "pkg_cache")
                val deleted = cacheDir.listFiles()?.sumOf { it.length() } ?: 0L
                cacheDir.deleteRecursively()
                cacheDir.mkdirs()
                appendLog("[PkgClean] Freed ${deleted / 1024} KB of cached packages.\n")
            }
            else -> {
                appendLog("[pkg] Supported subcommands: install <pkg...>, clean\n")
            }
        }
    }

    private fun executeInput() {
        val raw = inputField.text.toString()
        inputField.text.clear()
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return

        appendLog("$ $trimmed\n")

        when {
            trimmed.equals("setup-py", ignoreCase = true) ||
                trimmed.equals("py-setup", ignoreCase = true) ||
                trimmed.equals("SETUP PY", ignoreCase = true) -> {
                setupPythonEnvironment()
                return
            }
            trimmed == "pip" -> {
                runDirectShellCommand(buildPipLauncherCmd("--help"))
                return
            }
            trimmed == "perm-storage" -> {
                requestStoragePermissionsIfNeeded()
                return
            }
            trimmed == "python" || trimmed == "python3" || trimmed == "python3.14" -> {
                val pyBin = findPythonBinary()
                if (pyBin != null) {
                    runDirectShellCommand(buildPythonLauncherCmd("--version"))
                } else {
                    appendLog("[PyRunner] Python not found. Run 'setup-py' or 'pkg install python' first.\n")
                }
                return
            }
            trimmed.startsWith("python ") || trimmed.startsWith("python3 ") || trimmed.startsWith("python3.14 ") -> {
                val argsPart = trimmed.replaceFirst(Regex("^(python3(?:\\.14)?|python)\\s+"), "").trim()
                if (argsPart.startsWith("main.py")) {
                    runPythonWithAutoInstall(argsPart, makeExecutable = false)
                } else {
                    runDirectShellCommand(buildPythonLauncherCmd(argsPart))
                }
                return
            }
            trimmed == "cd" || trimmed.startsWith("cd ") -> {
                val arg = if (trimmed == "cd") "" else trimmed.removePrefix("cd ").trim()
                handleCdCommand(arg)
                return
            }
            trimmed == "wakelock-on" -> {
                setWakeLockFromCommand(true)
                return
            }
            trimmed == "wakelock-off" -> {
                setWakeLockFromCommand(false)
                return
            }
            trimmed == "tab-new" -> {
                createNewTab()
                return
            }
            trimmed.startsWith("tab-rename ") -> {
                val newTitle = trimmed.removePrefix("tab-rename ").trim()
                if (newTitle.isNotEmpty()) {
                    currentTab().title = newTitle
                    rebuildTabsBar(
                        Color.parseColor("#BB86FC"),
                        Color.parseColor("#1B122B"),
                        Color.parseColor("#150E22")
                    )
                    appendLog("[Tabs] Renamed active tab to '$newTitle'\n")
                }
                return
            }
            trimmed.startsWith("tab-") -> {
                val num = trimmed.removePrefix("tab-").trim().toIntOrNull()
                if (num != null && num - 1 in tabs.indices) {
                    switchToTab(num - 1)
                } else {
                    appendLog("[Tabs] Use tab-1..${tabs.size}, tab-new or tab-rename <name>\n")
                }
                return
            }
            trimmed == "sysinfo" -> {
                printSysInfo()
                return
            }
            trimmed == "watch-stop" -> {
                stopWatchTask()
                appendLog("[Watch] Stopped periodic task.\n")
                return
            }
            trimmed.startsWith("watch-cmd ") -> {
                val rest = trimmed.removePrefix("watch-cmd ").trim()
                val parts = rest.split(Regex("\\s+"), limit = 2)
                val sec = parts.firstOrNull()?.toLongOrNull()
                val cmd = parts.getOrNull(1)?.trim()
                if (sec != null && sec > 0 && !cmd.isNullOrEmpty()) {
                    startWatchTask(sec, cmd)
                } else {
                    appendLog("[Watch] Usage: watch-cmd <seconds> <command>\n")
                }
                return
            }
            trimmed.startsWith("grep-log ") -> {
                val query = trimmed.removePrefix("grep-log ").trim()
                val matches = currentTab().log.toString().lines().filter { it.contains(query, ignoreCase = true) }
                appendLog("\n[Grep '$query'] (${matches.size} lines)\n${matches.joinToString("\n")}\n\n")
                return
            }
            trimmed.startsWith("log-save ") -> {
                val fileName = trimmed.removePrefix("log-save ").trim()
                if (fileName.isNotEmpty()) {
                    val out = resolveFile(fileName)
                    out.writeText(currentTab().log.toString(), Charsets.UTF_8)
                    appendLog("[LogSave] Saved log to ${out.absolutePath}\n")
                }
                return
            }
            trimmed.startsWith("alias-add ") -> {
                val rest = trimmed.removePrefix("alias-add ").trim()
                val idx = rest.indexOf(' ')
                if (idx > 0) {
                    val name = rest.substring(0, idx).trim()
                    val cmd = rest.substring(idx + 1).trim()
                    customAliases[name] = cmd
                    appendLog("[Alias] Saved '$name' -> $cmd\n")
                } else {
                    appendLog("[Alias] Usage: alias-add <name> <command>\n")
                }
                return
            }
            trimmed.startsWith("alias-run ") -> {
                val name = trimmed.removePrefix("alias-run ").trim()
                val cmd = customAliases[name]
                if (cmd != null) {
                    appendLog("[Alias] Running '$name': $cmd\n")
                    runDirectShellCommand(cmd)
                } else {
                    appendLog("[Alias] Not found: '$name'\n")
                }
                return
            }
            trimmed == "alias-list" -> {
                val sb = StringBuilder("[Aliases]\n")
                if (customAliases.isEmpty()) sb.append("  (none)\n")
                else customAliases.forEach { (k, v) -> sb.append("  $k => $v\n") }
                appendLog(sb.toString())
                return
            }
            trimmed.startsWith("snip-save ") -> {
                val rest = trimmed.removePrefix("snip-save ").trim()
                val idx = rest.indexOf(' ')
                if (idx > 0) {
                    val name = rest.substring(0, idx).trim()
                    val code = rest.substring(idx + 1).replace("\\n", "\n")
                    codeSnippets[name] = code
                    appendLog("[Snippet] Saved snippet '$name'\n")
                } else {
                    appendLog("[Snippet] Usage: snip-save <name> <code>\n")
                }
                return
            }
            trimmed.startsWith("snip-paste ") -> {
                val parts = trimmed.removePrefix("snip-paste ").trim().split(Regex("\\s+"), limit = 2)
                val snipName = parts.firstOrNull().orEmpty()
                val targetFile = parts.getOrNull(1).orEmpty()
                val code = codeSnippets[snipName]
                if (code != null && targetFile.isNotEmpty()) {
                    val f = resolveFile(targetFile)
                    f.parentFile?.mkdirs()
                    f.appendText(code, Charsets.UTF_8)
                    appendLog("[Snippet] Pasted '$snipName' into ${f.absolutePath}\n")
                } else {
                    appendLog("[Snippet] Usage: snip-paste <snippet_name> <target_file>\n")
                }
                return
            }
            trimmed == "snip-list" -> {
                appendLog("[Snippets] Available: ${codeSnippets.keys.joinToString(", ")}\n")
                return
            }
            trimmed.startsWith("env-save ") -> {
                val profileName = trimmed.removePrefix("env-save ").trim()
                if (profileName.isNotEmpty()) {
                    envProfiles[profileName] = mapOf(
                        "PATH" to "${prefixDir.absolutePath}/bin:/system/bin:/system/xbin",
                        "LD_LIBRARY_PATH" to "${prefixDir.absolutePath}/lib",
                        "PYTHONUNBUFFERED" to "1",
                        "HOME" to homeDir.absolutePath
                    )
                    appendLog("[EnvProfile] Saved profile '$profileName'\n")
                }
                return
            }
            trimmed.startsWith("env-load ") -> {
                val profileName = trimmed.removePrefix("env-load ").trim()
                val prof = envProfiles[profileName]
                if (prof != null) {
                    val exports = prof.entries.joinToString(" && ") { "export ${it.key}=\"${it.value}\"" }
                    sendRaw((exports + "\n").toByteArray(Charsets.UTF_8))
                    appendLog("[EnvProfile] Activated '$profileName'\n")
                } else {
                    appendLog("[EnvProfile] Profile not found: '$profileName'\n")
                }
                return
            }
            trimmed == "env-list" -> {
                appendLog("[EnvProfiles] Saved: ${if (envProfiles.isEmpty()) "(none)" else envProfiles.keys.joinToString(", ")}\n")
                return
            }
            trimmed == "pkg-clean" -> {
                handlePkgCommand("clean")
                return
            }
            trimmed.startsWith("pkg-all ") -> {
                val query = trimmed.removePrefix("pkg-all ").trim()
                if (query.isNotEmpty()) {
                    installAllMatchingPackages(query)
                }
                return
            }
            trimmed.startsWith("pkg ") -> {
                handlePkgCommand(trimmed.removePrefix("pkg "))
                return
            }
            trimmed == "repo-list" -> {
                val sb = StringBuilder("[System Repositories]\n")
                repoUrls.forEachIndexed { i, url -> sb.append("  ${i + 1}. $url\n") }
                sb.append("[Python Repositories]\n")
                pyRepoUrls.forEachIndexed { i, url -> sb.append("  ${i + 1}. $url\n") }
                appendLog(sb.toString())
                return
            }
            trimmed.startsWith("repo-add ") -> {
                val newRepo = trimmed.removePrefix("repo-add ").trim().trimEnd('/')
                if (newRepo.isNotEmpty()) {
                    repoUrls.add(0, newRepo)
                    appendLog("[Repo] Added system repo: $newRepo\n")
                }
                return
            }
            trimmed.startsWith("py-repo-add ") -> {
                val newRepo = trimmed.removePrefix("py-repo-add ").trim().trimEnd('/')
                if (newRepo.isNotEmpty()) {
                    pyRepoUrls.add(0, newRepo)
                    appendLog("[PyRepo] Added Python repo: $newRepo\n")
                }
                return
            }
            trimmed.startsWith("pkg-install ") -> {
                val pkgs = trimmed.removePrefix("pkg-install ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (pkgs.isNotEmpty()) {
                    handlePkgCommand("install " + pkgs.joinToString(" "))
                }
                return
            }
            trimmed.startsWith("pip install ") || trimmed.contains(" -m pip install ") -> {
                val spec = trimmed.substringAfter("pip install ").trim()
                if (spec.isNotEmpty()) {
                    installPythonPackageFromRepos(spec, null)
                }
                return
            }
            trimmed.startsWith("py-install ") -> {
                val args = trimmed.removePrefix("py-install ").trim().split(Regex("\\s+"))
                val pkgSpec = args.firstOrNull().orEmpty()
                val customRepo = args.getOrNull(1)
                if (pkgSpec.isNotEmpty()) {
                    installPythonPackageFromRepos(pkgSpec, customRepo)
                }
                return
            }
            trimmed.startsWith("py-deps ") -> {
                val fileArg = trimmed.removePrefix("py-deps ").trim()
                installPythonDepsFromFile(fileArg)
                return
            }
            trimmed.startsWith("open ") -> {
                val pathArg = trimmed.removePrefix("open ").trim()
                openFileInTerminal(pathArg)
                return
            }
            trimmed.startsWith("append ") -> {
                val rest = trimmed.removePrefix("append ").trim()
                val spaceIdx = rest.indexOf(' ')
                if (spaceIdx > 0) {
                    val fileName = rest.substring(0, spaceIdx).trim()
                    val content = rest.substring(spaceIdx + 1)
                    appendToFile(fileName, content)
                } else {
                    appendLog("[File] Usage: append <file> <line_text>\n")
                }
                return
            }
            trimmed.startsWith("actpy ") -> {
                val target = trimmed.removePrefix("actpy ").trim()
                runPythonWithAutoInstall(target, makeExecutable = true)
                return
            }
            trimmed.startsWith("runpy ") -> {
                val target = trimmed.removePrefix("runpy ").trim()
                runPythonWithAutoInstall(target, makeExecutable = false)
                return
            }
            trimmed == "venv-on" -> {
                val venvCmd = if (File(homeDir, "venv/bin/python3").exists()) {
                    "export PATH='${homeDir.absolutePath}/venv/bin:\$PATH' PYTHONUNBUFFERED=1"
                } else {
                    buildPythonLauncherCmd("-m venv '${homeDir.absolutePath}/venv'") +
                        " && export PATH='${homeDir.absolutePath}/venv/bin:\$PATH' PYTHONUNBUFFERED=1"
                }
                runDirectShellCommand(venvCmd)
                return
            }
            trimmed == "lang-help" -> {
                appendLog(
                    "\n[NightShade Term by vyacheslav20k — Full Help]\n" +
                        "  Pydroid setup        : setup-py / SETUP PY\n" +
                        "  Python auto-deps run : python main.py / runpy <file.py> / actpy <file.py>\n" +
                        "  WakeLock & Session   : wakelock-on, wakelock-off (also in notification bar)\n" +
                        "  Tabs                 : tab-new, tab-rename <name>, tab-1..9\n" +
                        "  Navigation & files   : cd <dir>, open <file>, append <file> <text>, venv-on, perm-storage\n" +
                        "  Repos & Deps         : pkg install <pkg...>, pkg-all <filter>, pkg-install <pkg>, pip install <pkg>, py-install <pkg> [repo], py-deps <file.py>, pkg-clean\n" +
                        "  Aliases              : alias-add <name> <cmd>, alias-run <name>, alias-list\n" +
                        "  Snippets             : snip-save <name> <code>, snip-paste <name> <file>, snip-list\n" +
                        "  Env Profiles         : env-save <name>, env-load <name>, env-list\n" +
                        "  Tools                : grep-log <word>, log-save <file>, watch-cmd <sec> <cmd>, watch-stop, sysinfo\n" +
                        "  Runners              : runc / runcpp / runjava / runjs\n\n"
                )
                return
            }
        }

        val mappedCommand = when {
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
            else -> trimmed
        }

        runDirectShellCommand(mappedCommand)
    }

    private fun mapModuleToPipPackage(modName: String): String {
        return when (modName.lowercase()) {
            "bs4" -> "beautifulsoup4"
            "pil" -> "pillow"
            "cv2" -> "opencv-python"
            "yaml" -> "pyyaml"
            "skimage" -> "scikit-image"
            "sklearn" -> "scikit-learn"
            "crypto", "cryptodome" -> "pycryptodome"
            "discord" -> "discord.py"
            else -> modName
        }
    }

    private fun runPythonWithAutoInstall(scriptSpec: String, makeExecutable: Boolean) {
        val originTab = activeTabIndex
        val workDir = File(currentTab().currentDir.ifEmpty { homeDir.absolutePath })
        thread {
            val scriptFileName = scriptSpec.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
            if (makeExecutable && scriptFileName.isNotEmpty()) {
                ProcessBuilder("/system/bin/chmod", "+x", resolveFile(scriptFileName).absolutePath)
                    .start().waitFor()
            }

            if (!isPythonEnvReady()) {
                appendToTab(originTab, "[PyRunner] Python/pip not ready -> running auto bootstrap...\n")
                val indexCache = loadAllRepoIndexes(originTab)
                downloadAndUnpackQueue(baseBootstrapPackages, indexCache, originTab)
            }
            ensureSslAndCertifi(originTab)

            val triedPackages = mutableSetOf<String>()
            val maxRetries = 4

            for (attempt in 1..maxRetries) {
                appendToTab(originTab, "[PyRunner] Running via linker64: -u $scriptSpec (attempt $attempt/$maxRetries)\n")
                val proc = ProcessBuilder(
                    "/system/bin/sh", "-c",
                    buildPythonLauncherCmd("-u $scriptSpec")
                )
                    .directory(if (workDir.exists()) workDir else homeDir)
                    .redirectErrorStream(true)
                    .start()

                val outputBuf = StringBuilder()
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val cleanLine = line!!.replace(Regex("\u001B\\[[;\\d]*[A-Za-z]"), "")
                        outputBuf.append(cleanLine).append("\n")
                        appendToTab(originTab, cleanLine + "\n")
                    }
                }
                val exitCode = proc.waitFor()
                if (exitCode == 0) {
                    appendToTab(originTab, "[PyRunner] Finished successfully (exit code 0).\n")
                    return@thread
                }

                val missingModMatch = Regex("No module named '([^']+)'").find(outputBuf.toString())
                val missingMod = missingModMatch?.groupValues?.get(1)
                if (missingMod != null) {
                    val pipPkg = mapModuleToPipPackage(missingMod)
                    if (triedPackages.add(pipPkg)) {
                        appendToTab(originTab, "[AutoDeps] Missing module '$missingMod' -> installing '$pipPkg' from repos...\n")
                        val mirrors = pyRepoUrls
                        val primaryIndex = mirrors.first()
                        val extraIndexes = mirrors.drop(1).joinToString(" ") { "--extra-index-url \"$it\"" }
                        val pipProc = ProcessBuilder(
                            "/system/bin/sh", "-c",
                            buildPipLauncherCmd(
                                "install --break-system-packages --only-binary=:all: --index-url \"$primaryIndex\" $extraIndexes \"$pipPkg\""
                            )
                        ).redirectErrorStream(true).start()

                        pipProc.inputStream.bufferedReader(Charsets.UTF_8).use { pReader ->
                            var pLine: String?
                            while (pReader.readLine().also { pLine = it } != null) {
                                appendToTab(originTab, "[pip] $pLine\n")
                            }
                        }
                        val pipCode = pipProc.waitFor()
                        if (pipCode == 0) {
                            appendToTab(originTab, "[AutoDeps] Installed '$pipPkg'! Retrying script...\n")
                            continue
                        } else {
                            appendToTab(originTab, "[AutoDeps] Failed to install '$pipPkg' (pip code $pipCode).\n")
                            return@thread
                        }
                    }
                }

                appendToTab(originTab, "[PyRunner] Script exited with code $exitCode.\n")
                return@thread
            }
        }
    }

    private fun printSysInfo() {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        val freeSpaceMb = homeDir.freeSpace / (1024 * 1024)
        appendLog(
            "\n[SysInfo — NightShade Term by vyacheslav20k]\n" +
                "  Home:   ${homeDir.absolutePath}\n" +
                "  Prefix: ${prefixDir.absolutePath}\n" +
                "  Python: ${findPythonBinary() ?: "not found"}\n" +
                "  Cwd:    ${currentTab().currentDir}\n" +
                "  Tabs:   ${tabs.size} (active: ${currentTab().title})\n" +
                "  WakeLock: ${if (TermuxStyleService.isWakeLockHeld) "HELD" else "OFF"}\n" +
                "  Heap:   ${usedMb}MB / ${maxMb}MB\n" +
                "  Storage free: ${freeSpaceMb}MB\n\n"
        )
    }

    private fun startWatchTask(seconds: Long, command: String) {
        stopWatchTask()
        appendLog("[Watch] Every ${seconds}s running: $command (use 'watch-stop' or CTRL+C to stop)\n")
        activeWatchTask = watchScheduler.scheduleAtFixedRate({
            runDirectShellCommand(command)
        }, 0, seconds, TimeUnit.SECONDS)
    }

    private fun stopWatchTask() {
        activeWatchTask?.cancel(false)
        activeWatchTask = null
    }

    private fun installPythonPackageFromRepos(pkgSpec: String, customRepo: String?) {
        val originTab = activeTabIndex
        val mirrors = if (!customRepo.isNullOrBlank()) {
            listOf(customRepo.trim().trimEnd('/')) + pyRepoUrls
        } else {
            pyRepoUrls
        }
        val primaryIndex = mirrors.first()
        val extraIndexes = mirrors.drop(1).joinToString(" ") { "--extra-index-url \"$it\"" }

        appendToTab(originTab, "[PyRepo] Installing '$pkgSpec' via mirrors...\n")
        thread {
            try {
                if (!isPythonEnvReady()) {
                    appendToTab(originTab, "[PyRepo] Python/pip not found -> auto-installing python, pip, ca-certificates & deps...\n")
                    val indexCache = loadAllRepoIndexes(originTab)
                    downloadAndUnpackQueue(baseBootstrapPackages, indexCache, originTab)
                }
                ensureSslAndCertifi(originTab)

                if (findPythonBinary() == null) {
                    appendToTab(originTab, "[pip] ERROR: python3.14 not found after setup.\n")
                    return@thread
                }

                val wheelOnlyCmd = buildPipLauncherCmd(
                    "install --break-system-packages --only-binary=:all: --index-url \"$primaryIndex\" $extraIndexes $pkgSpec"
                )
                val wheelProc = ProcessBuilder("/system/bin/sh", "-c", wheelOnlyCmd)
                    .directory(homeDir)
                    .redirectErrorStream(true)
                    .start()

                val wheelOutput = StringBuilder()
                wheelProc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val clean = line!!.replace(Regex("\u001B\\[[;\\d]*[A-Za-z]"), "")
                        wheelOutput.append(clean).append("\n")
                        appendToTab(originTab, "[pip] $clean\n")
                    }
                }
                val wheelCode = wheelProc.waitFor()
                if (wheelCode == 0) {
                    appendToTab(originTab, "[PyRepo] Finished with exit code 0.\n")
                    return@thread
                }

                if (wheelOutput.contains("No matching distribution found")) {
                    appendToTab(
                        originTab,
                        "[PyRepo] No binary wheel found for some dependency (e.g. pydantic-core on cp314/arm64). " +
                            "Source build in sandbox is unsupported without native toolchain/wheels.\n"
                    )
                    return@thread
                }

                val fallbackCmd = buildPipLauncherCmd(
                    "install --break-system-packages --index-url \"$primaryIndex\" $extraIndexes $pkgSpec"
                )
                val proc = ProcessBuilder("/system/bin/sh", "-c", fallbackCmd)
                    .directory(homeDir)
                    .redirectErrorStream(true)
                    .start()

                proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val clean = line!!.replace(Regex("\u001B\\[[;\\d]*[A-Za-z]"), "")
                        appendToTab(originTab, "[pip] $clean\n")
                    }
                }
                val code = proc.waitFor()
                appendToTab(originTab, "[PyRepo] Finished with exit code $code.\n")
            } catch (e: Exception) {
                appendToTab(originTab, "[PyRepo] Error: ${e.message}\n")
            }
        }
    }

    private fun installPythonDepsFromFile(fileArg: String) {
        val target = resolveFile(fileArg)
        if (!target.exists() || target.isDirectory) {
            appendLog("[PyDeps] File not found: ${target.absolutePath}\n")
            return
        }
        val stdLib = setOf(
            "os", "sys", "re", "json", "math", "time", "datetime", "asyncio", "pathlib",
            "random", "logging", "typing", "collections", "itertools", "functools", "subprocess"
        )
        val imports = mutableSetOf<String>()
        target.readLines(Charsets.UTF_8).forEach { line ->
            val s = line.trim()
            val fromMatch = Regex("^from\\s+([a-zA-Z0-9_]+)").find(s)
            val impMatch = Regex("^import\\s+([a-zA-Z0-9_]+)").find(s)
            val mod = fromMatch?.groupValues?.get(1) ?: impMatch?.groupValues?.get(1)
            if (mod != null && mod !in stdLib) {
                imports.add(mapModuleToPipPackage(mod))
            }
        }
        if (imports.isEmpty()) {
            appendLog("[PyDeps] No external third-party imports found in ${target.name}.\n")
            return
        }
        val pkgs = imports.joinToString(" ")
        appendLog("[PyDeps] Detected dependencies: $pkgs\n")
        installPythonPackageFromRepos(pkgs, null)
    }

    private fun resolveFile(pathArg: String): File {
        val f = File(pathArg)
        if (f.isAbsolute) return f
        val baseDir = File(currentTab().currentDir.ifEmpty { homeDir.absolutePath })
        return File(baseDir, pathArg)
    }

    private fun openFileInTerminal(pathArg: String) {
        val target = resolveFile(pathArg)
        if (!target.exists() || target.isDirectory) {
            appendLog("[File] Not found: ${target.absolutePath}\n")
            return
        }
        try {
            val content = target.readText(Charsets.UTF_8)
            appendLog("\n--- ${target.name} (${target.length()} bytes) ---\n$content\n--- end of ${target.name} ---\n")
        } catch (e: Exception) {
            appendLog("[File] Read error: ${e.message}\n")
        }
    }

    private fun appendToFile(fileName: String, lineText: String) {
        val target = resolveFile(fileName)
        try {
            target.parentFile?.mkdirs()
            target.appendText(lineText + "\n", Charsets.UTF_8)
            appendLog("[File] Appended line to ${target.absolutePath}\n")
        } catch (e: Exception) {
            appendLog("[File] Write error: ${e.message}\n")
        }
    }

    private fun installAllMatchingPackages(query: String) {
        val originTab = activeTabIndex
        thread {
            val indexCache = loadAllRepoIndexes(originTab)
            val matchedNames = mutableSetOf<String>()
            indexCache.values.forEach { pkgMap ->
                pkgMap.keys.filter { it.contains(query, ignoreCase = true) }.forEach { matchedNames.add(it) }
            }
            if (matchedNames.isEmpty()) {
                appendToTab(originTab, "[PkgAll] No packages matching '$query' found in indexes.\n")
                return@thread
            }
            appendToTab(originTab, "[PkgAll] Found ${matchedNames.size} packages matching '$query'. Downloading all + deps...\n")
            downloadAndUnpackQueue(matchedNames.toList(), indexCache, originTab)
        }
    }

    private fun loadAllRepoIndexes(originTab: Int): MutableMap<String, Map<String, RepoPackageInfo>> {
        val indexCache = mutableMapOf<String, Map<String, RepoPackageInfo>>()
        for (repo in repoUrls) {
            val base = repo.trimEnd('/')
            val packagesIndexUrl = "$base/dists/stable/main/binary-aarch64/Packages"
            try {
                val indexText = downloadText(packagesIndexUrl)
                indexCache[base] = parsePackagesIndex(indexText)
            } catch (e: Exception) {
                appendToTab(originTab, "[Repo] Index error from $base: ${e.message}\n")
            }
        }
        return indexCache
    }

    private fun installPackageWithDeps(rootPkgNames: List<String>) {
        val originTab = activeTabIndex
        thread {
            val indexCache = loadAllRepoIndexes(originTab)
            downloadAndUnpackQueue(rootPkgNames, indexCache, originTab)
            if (rootPkgNames.any { it in setOf("python", "python-pip", "ca-certificates", "openssl") }) {
                ensureSslAndCertifi(originTab)
            }
        }
    }

    private fun downloadAndUnpackQueue(
        rootPkgNames: List<String>,
        indexCache: Map<String, Map<String, RepoPackageInfo>>,
        originTab: Int
    ) {
        val cacheDir = File(homeDir, "pkg_cache").apply { mkdirs() }
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        rootPkgNames.forEach { queue.addLast(it) }

        while (queue.isNotEmpty()) {
            val pkgName = queue.removeFirst()
            if (!visited.add(pkgName)) continue

            var installedThisPkg = false
            for (repo in repoUrls) {
                val base = repo.trimEnd('/')
                val pkgMap = indexCache[base]
                val info = pkgMap?.get(pkgName)

                if (info != null) {
                    val debUrl = "$base/${info.filename}"
                    val outDeb = File(cacheDir, info.filename.substringAfterLast("/"))
                    appendToTab(originTab, "[Deps] Downloading '$pkgName' ($debUrl)...\n")
                    try {
                        downloadToFile(debUrl, outDeb)
                        appendToTab(originTab, "[Download Complete] Saved ${outDeb.name} (${outDeb.length()} bytes)\n")
                        unpackArchiveToPrefix(outDeb, cacheDir, originTab)
                        info.depends.forEach { dep ->
                            if (dep !in visited) queue.addLast(dep)
                        }
                        installedThisPkg = true
                        break
                    } catch (e: Exception) {
                        appendToTab(originTab, "[Repo] Failed '$pkgName' from $base: ${e.message}\n")
                    }
                } else {
                    val firstLetter = pkgName.first().lowercaseChar()
                    val fallbackCandidates = listOf(
                        "$base/pool/main/$firstLetter/$pkgName/${pkgName}_aarch64.deb",
                        "$base/pool/main/$firstLetter/$pkgName/$pkgName.tar.gz"
                    )
                    for (cand in fallbackCandidates) {
                        try {
                            val outFile = File(cacheDir, cand.substringAfterLast("/"))
                            downloadToFile(cand, outFile)
                            appendToTab(originTab, "[Download Complete] Saved ${outFile.name} (${outFile.length()} bytes)\n")
                            unpackArchiveToPrefix(outFile, cacheDir, originTab)
                            installedThisPkg = true
                            break
                        } catch (_: Exception) {
                        }
                    }
                    if (installedThisPkg) break
                }
            }

            if (!installedThisPkg) {
                appendToTab(originTab, "[Deps] Skipped/not found: '$pkgName'\n")
            }
        }

        appendToTab(originTab, "[Deps] Finished queue (${visited.size} packages processed).\n")
    }

    private fun parsePackagesIndex(indexText: String): Map<String, RepoPackageInfo> {
        val result = mutableMapOf<String, RepoPackageInfo>()
        val blocks = indexText.split("\n\n")
        for (block in blocks) {
            if (block.isBlank()) continue
            var name: String? = null
            var filename: String? = null
            val deps = mutableListOf<String>()

            for (line in block.lines()) {
                when {
                    line.startsWith("Package: ") -> name = line.removePrefix("Package: ").trim()
                    line.startsWith("Filename: ") -> filename = line.removePrefix("Filename: ").trim()
                    line.startsWith("Depends: ") || line.startsWith("Pre-Depends: ") -> {
                        val rawDeps = line.substringAfter(": ").split(",")
                        for (part in rawDeps) {
                            val firstChoice = part.split("|").first().trim()
                            val cleanPkg = firstChoice.substringBefore("(").trim()
                            if (cleanPkg.isNotEmpty()) {
                                deps.add(cleanPkg)
                            }
                        }
                    }
                }
            }
            if (name != null && filename != null) {
                result[name] = RepoPackageInfo(name, filename, deps)
            }
        }
        return result
    }

    private fun extractDataTarFromDeb(debFile: File, targetDir: File): File? {
        debFile.inputStream().buffered().use { input ->
            val magic = ByteArray(8)
            if (input.readNBytesExact(magic) != 8) return null
            if (String(magic, Charsets.US_ASCII) != "!<arch>\n") return null

            val header = ByteArray(60)
            while (true) {
                val hRead = input.readNBytesExact(header)
                if (hRead < 60) break

                val rawName = String(header, 0, 16, Charsets.US_ASCII).trim().removeSuffix("/")
                val sizeStr = String(header, 48, 10, Charsets.US_ASCII).trim()
                val fileSize = sizeStr.toLongOrNull() ?: break

                if (rawName.startsWith("data.tar.")) {
                    val outTar = File(targetDir, rawName)
                    var remaining = fileSize
                    val buf = ByteArray(8192)
                    FileOutputStream(outTar).use { out ->
                        while (remaining > 0) {
                            val toRead = minOf(remaining, buf.size.toLong()).toInt()
                            val n = input.read(buf, 0, toRead)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                    if (fileSize % 2L != 0L) {
                        input.skip(1)
                    }
                    return outTar
                } else {
                    var toSkip = fileSize + (if (fileSize % 2L != 0L) 1L else 0L)
                    while (toSkip > 0) {
                        val skipped = input.skip(toSkip)
                        if (skipped <= 0) {
                            if (input.read() == -1) break
                            toSkip -= 1
                        } else {
                            toSkip -= skipped
                        }
                    }
                }
            }
        }
        return null
    }

    private fun InputStream.readNBytesExact(dest: ByteArray): Int {
        var total = 0
        while (total < dest.size) {
            val n = read(dest, total, dest.size - total)
            if (n < 0) return if (total == 0) 0 else total
            total += n
        }
        return total
    }

    private fun decompressTarStream(dataTar: File, outTar: File, targetTab: Int): Boolean {
        return try {
            when {
                dataTar.name.endsWith(".gz") -> {
                    GZIPInputStream(dataTar.inputStream().buffered()).use { gzIn ->
                        FileOutputStream(outTar).use { out ->
                            gzIn.copyTo(out)
                        }
                    }
                    true
                }
                dataTar.name.endsWith(".xz") -> {
                    val cls = Class.forName("org.tukaani.xz.XZInputStream")
                    val ctor = cls.getConstructor(InputStream::class.java)
                    val xzStream = ctor.newInstance(dataTar.inputStream().buffered()) as InputStream
                    xzStream.use { xzIn ->
                        FileOutputStream(outTar).use { out ->
                            xzIn.copyTo(out)
                        }
                    }
                    true
                }
                dataTar.name.endsWith(".tar") -> {
                    dataTar.copyTo(outTar, overwrite = true)
                    true
                }
                else -> {
                    appendToTab(targetTab, "[Repo] Unsupported archive compression: ${dataTar.name}\n")
                    false
                }
            }
        } catch (_: ClassNotFoundException) {
            appendToTab(targetTab, "[Repo] Missing org.tukaani:xz dependency for ${dataTar.name}\n")
            false
        } catch (e: Exception) {
            appendToTab(targetTab, "[Repo] Decompress error (${dataTar.name}): ${e.message}\n")
            false
        }
    }

    private fun unpackArchiveToPrefix(archiveFile: File, workDir: File, targetTab: Int) {
        try {
            appendToTab(targetTab, "[Repo] Unpacking ${archiveFile.name} into ${prefixDir.absolutePath}...\n")
            if (archiveFile.name.endsWith(".deb")) {
                val extractDir = File(workDir, "extract_tmp").apply {
                    deleteRecursively()
                    mkdirs()
                }

                val dataTar = extractDataTarFromDeb(archiveFile, extractDir)
                if (dataTar == null) {
                    appendToTab(targetTab, "[Repo] No data.tar.* entry found in ${archiveFile.name}\n")
                    extractDir.deleteRecursively()
                    return
                }

                val stagedDir = File(extractDir, "staged").apply { mkdirs() }
                val rawTarFile = File(extractDir, "uncompressed_data.tar")
                if (!decompressTarStream(dataTar, rawTarFile, targetTab)) {
                    extractDir.deleteRecursively()
                    return
                }

                val untar = ProcessBuilder(
                    "/system/bin/tar", "-xf", rawTarFile.absolutePath, "-C", stagedDir.absolutePath
                ).redirectErrorStream(true).start()
                val untarOut = untar.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
                val untarCode = untar.waitFor()
                if (untarCode != 0) {
                    appendToTab(targetTab, "[Repo] tar failed ($untarCode): $untarOut\n")
                    extractDir.deleteRecursively()
                    return
                }

                val termuxUsr = File(stagedDir, "data/data/com.termux/files/usr")
                val sourceRoot = if (termuxUsr.exists()) termuxUsr else stagedDir
                val cpProc = ProcessBuilder(
                    "/system/bin/sh", "-c",
                    "cp -rn '${sourceRoot.absolutePath}/.' '${prefixDir.absolutePath}/' 2>/dev/null || " +
                        "cp -r '${sourceRoot.absolutePath}/.' '${prefixDir.absolutePath}/'"
                ).redirectErrorStream(true).start()
                val cpOut = cpProc.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
                val cpCode = cpProc.waitFor()
                if (cpCode != 0 && cpOut.isNotEmpty()) {
                    appendToTab(targetTab, "[Repo] cp warning ($cpCode): $cpOut\n")
                }

                extractDir.deleteRecursively()
            } else if (archiveFile.name.endsWith(".tar.gz") || archiveFile.name.endsWith(".tgz")) {
                val rawTarFile = File(workDir, "uncompressed_tgz.tar")
                if (decompressTarStream(archiveFile, rawTarFile, targetTab)) {
                    ProcessBuilder(
                        "/system/bin/tar", "-xf", rawTarFile.absolutePath, "-C", prefixDir.absolutePath
                    ).redirectErrorStream(true).start().waitFor()
                    rawTarFile.delete()
                }
            }

            ProcessBuilder(
                "/system/bin/chmod", "-R", "755", File(prefixDir, "bin").absolutePath
            ).start().waitFor()

            appendToTab(targetTab, "[Installed] ${archiveFile.name} is ready in ${prefixDir.absolutePath}/bin!\n")
        } catch (e: Exception) {
            appendToTab(targetTab, "[Repo] Unpack error: ${e.message}\n")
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
        outFile.parentFile?.mkdirs()
        conn.inputStream.use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output)
            }
        }
        conn.disconnect()
    }

    private fun appendLog(text: String) {
        appendToTab(activeTabIndex, text)
    }

    private fun appendToTab(tabIdx: Int, text: String) {
        if (tabIdx !in tabs.indices) return
        tabs[tabIdx].log.append(text)
        runOnUiThread {
            if (tabIdx == activeTabIndex) {
                outputView.append(text)
                scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }
    }

    private fun sendRaw(bytes: ByteArray) {
        writeExecutor.execute {
            try {
                ptyOut?.write(bytes)
                ptyOut?.flush()
            } catch (_: Exception) {
            }
        }
    }
}
