package com.wheelchairdrivecontroller.logging

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatSpinner
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.wheelchairdrivecontroller.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogViewerActivity : AppCompatActivity() {

    private lateinit var rvLogFiles: RecyclerView
    private lateinit var logContentContainer: View
    private lateinit var tvLogFileName: TextView
    private lateinit var tvLogContent: TextView
    private lateinit var etSearch: TextInputEditText
    private lateinit var svLogContent: View
    private lateinit var btnBackToList: MaterialButton

    private var logFiles: List<SmoovLogger.LogFileInfo> = emptyList()
    private var currentFileContent: String = ""
    private var currentFileName: String = ""
    private var logLevelSpinner: AppCompatSpinner? = null
    private val logLevels = arrayOf(
        SmoovLogger.Level.VERBOSE,
        SmoovLogger.Level.DEBUG,
        SmoovLogger.Level.INFO,
        SmoovLogger.Level.WARN,
        SmoovLogger.Level.ERROR
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log_viewer)

        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowHomeEnabled(true)

        rvLogFiles = findViewById(R.id.rvLogFiles)
        logContentContainer = findViewById(R.id.logContentContainer)
        tvLogFileName = findViewById(R.id.tvLogFileName)
        tvLogContent = findViewById(R.id.tvLogContent)
        etSearch = findViewById(R.id.etSearch)
        svLogContent = findViewById(R.id.svLogContent)
        btnBackToList = findViewById(R.id.btnBackToList)

        rvLogFiles.layoutManager = LinearLayoutManager(this)
        rvLogFiles.adapter = LogFileAdapter()

        btnBackToList.setOnClickListener { showFileList() }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = filterLogContent(s.toString())
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        loadLogFiles()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.log_viewer_menu, menu)

        val levelItem = menu.findItem(R.id.actionLogLevel)
        logLevelSpinner = levelItem.actionView as? AppCompatSpinner
        logLevelSpinner?.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, logLevels.map { it.name })
        logLevelSpinner?.setSelection(logLevels.indexOf(SmoovLogger.getMinLevel()))
        logLevelSpinner?.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                SmoovLogger.setMinLevel(logLevels[position])
                Toast.makeText(this@LogViewerActivity, getString(R.string.log_level_changed, logLevels[position].name), Toast.LENGTH_SHORT).show()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        return true

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { onBackPressed(); true }
            R.id.actionExportAll -> { exportAllLogs(); true }
            R.id.actionDeleteAll -> { confirmDeleteAll(); true }
            R.id.actionRefresh -> { loadLogFiles(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onBackPressed() {
        if (logContentContainer.visibility == View.VISIBLE) {
            showFileList()
        } else {
            super.onBackPressed()
        }
    }

    private fun loadLogFiles() {
        logFiles = SmoovLogger.getLogFiles()
        (rvLogFiles.adapter as LogFileAdapter).notifyDataSetChanged()
        if (logFiles.isEmpty()) {
            Toast.makeText(this, R.string.log_no_files, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showFileList() {
        logContentContainer.visibility = View.GONE
        rvLogFiles.visibility = View.VISIBLE
        etSearch.text?.clear()
        supportActionBar?.title = getString(R.string.log_viewer_title)
    }

    private fun showLogContent(fileInfo: SmoovLogger.LogFileInfo) {
        currentFileName = fileInfo.fileName
        currentFileContent = SmoovLogger.readLogFile(fileInfo.fileName)

        val displayName = formatFileName(fileInfo)
        tvLogFileName.text = displayName
        tvLogContent.text = currentFileContent
        etSearch.text?.clear()

        rvLogFiles.visibility = View.GONE
        logContentContainer.visibility = View.VISIBLE
        supportActionBar?.title = displayName
    }

    private fun formatFileName(info: SmoovLogger.LogFileInfo): String {
        val date = try {
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).parse(info.sessionId)
        } catch (e: Exception) { null }
        val dateStr = date?.let { SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(it) } ?: info.sessionId
        val sizeStr = formatFileSize(info.sizeBytes)
        return if (info.partNumber > 1) {
            "$dateStr (Teil ${info.partNumber}) - $sizeStr"
        } else {
            "$dateStr - $sizeStr"
        }
    }

    private fun formatFileSize(bytes: Long): String {
        return when {
            bytes < 1024 -> "${bytes} B"
            bytes < 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    private fun filterLogContent(query: String) {
        if (query.isBlank()) {
            tvLogContent.text = currentFileContent
        } else {
            val filtered = currentFileContent.lines()
                .filter { it.contains(query, ignoreCase = true) }
                .joinToString("\n")
            tvLogContent.text = if (filtered.isBlank()) getString(R.string.log_no_matches) else filtered
        }
    }

    private fun exportAllLogs() {
        if (logFiles.isEmpty()) {
            Toast.makeText(this, R.string.log_no_files, Toast.LENGTH_SHORT).show()
            return
        }
        val fileInfo = logFiles.first()
        val uri = SmoovLogger.exportLogFile(fileInfo.fileName, this)
        if (uri != null) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_SUBJECT, "SMOOV Log: ${fileInfo.fileName}")
            }
            startActivity(Intent.createChooser(intent, getString(R.string.log_export_chooser)))
        } else {
            Toast.makeText(this, R.string.log_export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun exportCurrentLog() {
        val uri = SmoovLogger.exportLogFile(currentFileName, this)
        if (uri != null) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_SUBJECT, "SMOOV Log: $currentFileName")
            }
            startActivity(Intent.createChooser(intent, getString(R.string.log_export_chooser)))
        } else {
            Toast.makeText(this, R.string.log_export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDeleteAll() {
        AlertDialog.Builder(this)
            .setTitle(R.string.log_delete_all_confirm_title)
            .setMessage(R.string.log_delete_all_confirm_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                if (SmoovLogger.deleteAllLogs()) {
                    Toast.makeText(this, R.string.log_deleted_all, Toast.LENGTH_SHORT).show()
                    loadLogFiles()
                    showFileList()
                } else {
                    Toast.makeText(this, R.string.log_delete_failed, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private inner class LogFileAdapter : RecyclerView.Adapter<LogFileViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LogFileViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_log_file, parent, false)
            return LogFileViewHolder(view)
        }

        override fun onBindViewHolder(holder: LogFileViewHolder, position: Int) {
            holder.bind(logFiles[position])
        }

        override fun getItemCount() = logFiles.size
    }

    private inner class LogFileViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val tvFileName: TextView = view.findViewById(R.id.tvItemFileName)
        private val tvFileSize: TextView = view.findViewById(R.id.tvItemFileSize)
        private val btnView: MaterialButton = view.findViewById(R.id.btnItemView)
        private val btnExport: MaterialButton = view.findViewById(R.id.btnItemExport)
        private val btnDelete: MaterialButton = view.findViewById(R.id.btnItemDelete)

        fun bind(fileInfo: SmoovLogger.LogFileInfo) {
            tvFileName.text = formatFileName(fileInfo)
            tvFileSize.text = formatFileSize(fileInfo.sizeBytes)

            btnView.setOnClickListener { showLogContent(fileInfo) }
            btnExport.setOnClickListener {
                val uri = SmoovLogger.exportLogFile(fileInfo.fileName, this@LogViewerActivity)
                if (uri != null) {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, getString(R.string.log_export_chooser)))
                } else {
                    Toast.makeText(itemView.context, R.string.log_export_failed, Toast.LENGTH_SHORT).show()
                }
            }
            btnDelete.setOnClickListener {
                AlertDialog.Builder(itemView.context)
                    .setTitle(R.string.log_delete_confirm_title)
                    .setMessage(getString(R.string.log_delete_confirm_message, fileInfo.fileName))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        if (SmoovLogger.deleteLogFile(fileInfo.fileName)) {
                            Toast.makeText(itemView.context, R.string.log_deleted, Toast.LENGTH_SHORT).show()
                            loadLogFiles()
                        } else {
                            Toast.makeText(itemView.context, R.string.log_delete_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .show()
            }
        }
    }

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, LogViewerActivity::class.java))
        }
    }
}