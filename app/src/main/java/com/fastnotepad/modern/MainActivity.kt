package com.fastnotepad.modern

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            val uris = mutableListOf<Uri>()
            if (result.resultCode == RESULT_OK && data != null) {
                data.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) {
                        uris.add(clip.getItemAt(i).uri)
                    }
                } ?: data.data?.let { uri ->
                    uris.add(uri)
                }
            }
            filePathCallback?.onReceiveValue(if (uris.isNotEmpty()) uris.toTypedArray() else null)
            filePathCallback = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestLegacyStorageIfNeeded()
        ensureBaseFolderExists()

        webView = WebView(this)
        setContentView(webView)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.databaseEnabled = true

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                filePickerLauncher.launch(Intent.createChooser(intent, "Select files"))
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.grant(request.resources)
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    runOnUiThread {
                        Toast.makeText(
                            this@MainActivity,
                            "JS Error (line ${consoleMessage.lineNumber()}): ${consoleMessage.message()}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                return super.onConsoleMessage(consoleMessage)
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                ensureBaseFolderExists()
            }
        }

        webView.loadUrl("file:///android_asset/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("if(typeof handleAndroidBack==='function'){handleAndroidBack();}else{false;}", null)
            }
        })
    }

    override fun onResume() {
        super.onResume()
        ensureBaseFolderExists()
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if(typeof syncFromDevice==='function'){syncFromDevice();}", null)
        }
    }

    private fun getRootNotesDir(): File {
        val docsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        val inDocs = File(docsDir, "LiteNotePad")
        if (inDocs.exists() || inDocs.mkdirs()) {
            return inDocs
        }
        val externalRoot = Environment.getExternalStorageDirectory()
        val inRoot = File(externalRoot, "LiteNotePad")
        if (inRoot.exists() || inRoot.mkdirs()) {
            return inRoot
        }
        return File(getExternalFilesDir(null) ?: filesDir, "LiteNotePad")
    }

    private fun ensureBaseFolderExists() {
        try {
            val rootDir = getRootNotesDir()
            if (!rootDir.exists()) rootDir.mkdirs()
            val trashDir = File(rootDir, ".Trash")
            if (!trashDir.exists()) trashDir.mkdirs()
        } catch (_: Exception) {
        }
    }

    private fun requestLegacyStorageIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val perms = arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            )
            val missing = perms.filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), 102)
            }
        }
    }

    private fun sanitizeName(name: String, fallback: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        return if (cleaned.isEmpty()) fallback else cleaned
    }

    private fun deleteMatchingTxtFiles(baseDir: File, targetBaseLower: String) {
        if (!baseDir.exists()) return
        baseDir.walkTopDown().forEach { entry ->
            if (entry.isFile && entry.name.endsWith(".txt", ignoreCase = true)) {
                if (entry.nameWithoutExtension.trim().lowercase() == targetBaseLower) {
                    try {
                        entry.delete()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun getStoragePath(): String {
            ensureBaseFolderExists()
            return getRootNotesDir().absolutePath
        }

        @JavascriptInterface
        fun getClipboardText(): String {
            return try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip: ClipData? = cm.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0)?.coerceToText(this@MainActivity)?.toString() ?: ""
                } else {
                    ""
                }
            } catch (_: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun saveNoteFile(title: String, content: String, oldTitle: String, deleted: Boolean): Boolean {
            return try {
                ensureBaseFolderExists()
                val root = getRootNotesDir()
                val safeTitle = sanitizeName(title, "Untitled")
                val safeOldTitle = sanitizeName(oldTitle, "")

                if (safeOldTitle.isNotEmpty() && safeOldTitle != safeTitle) {
                    val oldActive = File(root, "$safeOldTitle.txt")
                    if (oldActive.exists()) oldActive.delete()
                    val oldTrash = File(File(root, ".Trash"), "$safeOldTitle.txt")
                    if (oldTrash.exists()) oldTrash.delete()
                }

                val activeFile = File(root, "$safeTitle.txt")
                val trashDir = File(root, ".Trash")
                if (!trashDir.exists()) trashDir.mkdirs()
                val trashFile = File(trashDir, "$safeTitle.txt")

                if (deleted) {
                    if (activeFile.exists()) activeFile.delete()
                    trashFile.writeText(content, Charsets.UTF_8)
                } else {
                    if (trashFile.exists()) trashFile.delete()
                    activeFile.writeText(content, Charsets.UTF_8)
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun deleteNoteFileForever(title: String, deleted: Boolean): Boolean {
            return try {
                val root = getRootNotesDir()
                val safeTitle = sanitizeName(title, "Untitled")
                deleteMatchingTxtFiles(root, safeTitle.trim().lowercase())
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun readAllFromDevice(): String {
            val result = JSONObject()
            val notesArr = JSONArray()

            try {
                ensureBaseFolderExists()
                val root = getRootNotesDir()

                val rootTxtFiles = root.listFiles()?.filter { it.isFile && it.name.endsWith(".txt", ignoreCase = true) } ?: emptyList()
                for (file in rootTxtFiles) {
                    val noteObj = JSONObject()
                    noteObj.put("title", file.nameWithoutExtension)
                    noteObj.put("content", file.readText(Charsets.UTF_8))
                    noteObj.put("deleted", false)
                    noteObj.put("updatedAt", file.lastModified())
                    notesArr.put(noteObj)
                }

                val subDirs = root.listFiles()?.filter { it.isDirectory } ?: emptyList()
                for (dir in subDirs) {
                    val isTrash = dir.name == ".Trash"
                    val txtFiles = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".txt", ignoreCase = true) } ?: emptyList()
                    for (file in txtFiles) {
                        val noteObj = JSONObject()
                        noteObj.put("title", file.nameWithoutExtension)
                        noteObj.put("content", file.readText(Charsets.UTF_8))
                        noteObj.put("deleted", isTrash)
                        noteObj.put("updatedAt", file.lastModified())
                        notesArr.put(noteObj)
                    }
                }
            } catch (_: Exception) {
            }

            result.put("notes", notesArr)
            return result.toString()
        }

        @JavascriptInterface
        fun showToast(msg: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun exitApp() {
            runOnUiThread {
                finish()
            }
        }
    }
}
