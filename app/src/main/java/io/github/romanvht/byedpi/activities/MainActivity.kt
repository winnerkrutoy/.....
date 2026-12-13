package io.github.romanvht.byedpi.activities

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.*
import io.github.romanvht.byedpi.databinding.ActivityMainBinding
import io.github.romanvht.byedpi.services.ServiceManager
import io.github.romanvht.byedpi.services.TestService
import io.github.romanvht.byedpi.services.appStatus
import io.github.romanvht.byedpi.utility.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import kotlin.system.exitProcess

class MainActivity : BaseActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var historyUtils: HistoryUtils

    companion object {
        private val TAG: String = MainActivity::class.java.simpleName
        private const val BATTERY_OPTIMIZATION_REQUESTED = "battery_optimization_requested"

        private fun collectLogs(): String? {
            return try {
                val process = Runtime.getRuntime().exec("logcat *:D -d")
                process.inputStream.bufferedReader().use { reader ->
                    reader.readText()
                }
            } catch (exception: Exception) {
                Log.e(TAG, "Failed to collect logs", exception)
                null
            }
        }
    }

    private val vpnRegister =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) {
                ServiceManager.start(this, Mode.VPN)
            } else {
                Toast.makeText(this, R.string.vpn_permission_denied, Toast.LENGTH_SHORT).show()
                updateStatus()
            }
        }

    private val logsRegister = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
        ::handleLogsFileResult
    )

    private fun handleLogsFileResult(result: ActivityResult) {
        if (result.resultCode != RESULT_OK) return
        val data = result.data ?: return
        val uri = data.data
        val path = data.getStringExtra(FileActivity.EXTRA_PATH)
        val file = if (path == null) null else File(path)
        if (uri == null && file == null) return

        lifecycleScope.launch(Dispatchers.IO) {
            val logs = collectLogs()
            if (logs == null) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, R.string.logs_failed, Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            try {
                val outputStream = when {
                    uri != null -> contentResolver.openOutputStream(uri)
                    file != null -> file.outputStream()
                    else -> null
                }
                if (outputStream == null) {
                    Log.e(TAG, "Failed to open output stream")
                } else {
                    outputStream.use { stream ->
                        stream.write(logs.toByteArray())
                    }
                }
            } catch (exception: Exception) {
                Log.e(TAG, "Failed to save logs", exception)
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            Log.d(TAG, "Received intent: ${intent?.action}")

            if (intent == null) {
                Log.w(TAG, "Received null intent")
                return
            }

            val senderOrd = intent.getIntExtra(SENDER, -1)
            val sender = Sender.entries.getOrNull(senderOrd)
            if (sender == null) {
                Log.w(TAG, "Received intent with unknown sender: $senderOrd")
                return
            }

            when (val action = intent.action) {
                STARTED_BROADCAST,
                STOPPED_BROADCAST -> updateStatus()

                FAILED_BROADCAST -> {
                    Toast.makeText(
                        context,
                        getString(R.string.failed_to_start, sender.name),
                        Toast.LENGTH_SHORT,
                    ).show()
                    updateStatus()
                }

                else -> Log.w(TAG, "Unknown action: $action")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            ServiceManager.refresh(this)

            binding = ActivityMainBinding.inflate(layoutInflater)
            setContentView(binding.root)
            setupToolbar()

            historyUtils = HistoryUtils(this)

            val intentFilter = IntentFilter().apply {
                addAction(STARTED_BROADCAST)
                addAction(STOPPED_BROADCAST)
                addAction(FAILED_BROADCAST)
            }

            @SuppressLint("UnspecifiedRegisterReceiverFlag")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, intentFilter, RECEIVER_EXPORTED)
            } else {
                registerReceiver(receiver, intentFilter)
            }

            binding.statusButtonCard.setOnClickListener {
                binding.statusButtonCard.isClickable = false

                val (status, _) = appStatus
                when (status) {
                    AppStatus.Halted -> start()
                    AppStatus.Running -> stop()
                }

                binding.statusButtonCard.postDelayed({
                    binding.statusButtonCard.isClickable = true
                }, 1000)
            }

            binding.statusButtonCard.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    binding.statusButtonCard.strokeWidth = 10
                    binding.statusButtonCard.strokeColor = android.graphics.Color.argb(100, 0, 0, 0)
                } else {
                    binding.statusButtonCard.strokeWidth = 0
                }
            }

            binding.settingsButton.setOnClickListener {
                if (TestService.isRunning) {
                    Toast.makeText(this, R.string.test_unavailable, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                if (appStatus.first == AppStatus.Running) {
                    Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                val intent = Intent(this, SettingsActivity::class.java)
                startActivity(intent)
            }

            binding.editorButton.setOnClickListener {
                val useCmdSettings = getPreferences().getCmdEnable()

                if (!useCmdSettings && appStatus.first == AppStatus.Running) {
                    Toast.makeText(this, R.string.settings_unavailable, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                val intent = Intent(this, SettingsActivity::class.java)
                intent.putExtra("open_fragment", if (useCmdSettings) "cmd" else "ui")
                startActivity(intent)
            }

            binding.testProxyButton.setOnClickListener {
                startActivity(Intent(this, TestActivity::class.java))
            }

            binding.domainListsButton.setOnClickListener {
                val intent = Intent(this, TestSettingsActivity::class.java)
                intent.putExtra("open_fragment", "domain_lists")
                startActivity(intent)
            }

            binding.strategyButton.setOnClickListener {
                showStrategyPicker()
            }

            if (!PermissionUtils.hasNotificationPermission(this)) {
                PermissionUtils.requestNotificationPermission(this, 1)
            } else {
                requestBatteryOptimization()
            }

            if (!TestService.isRunning && getPreferences().getBoolean("auto_connect", false) &&
                appStatus.first != AppStatus.Running) {
                this.start()
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Crash in onCreate", e)
            val tv = TextView(this).apply {
                text = "Ошибка запуска:\n${e.stackTraceToString()}"
                setPadding(32, 32, 32, 32)
                setTextIsSelectable(true)
            }
            val sv = ScrollView(this).apply { addView(tv) }
            setContentView(sv)
        }
    }

    override fun onResume() {
        super.onResume()
        ServiceManager.refresh(this)
        updateStatus()
        updateStrategyButton()
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(receiver)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode == 1) {
            requestBatteryOptimization()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_diagnostics -> {
                showDiagnostics()
                true
            }

            R.id.action_save_logs -> {
                val intent = Intent(this, FileActivity::class.java)
                intent.putExtra(FileActivity.EXTRA_MODE, FileActivity.MODE_CREATE)
                intent.putExtra(FileActivity.EXTRA_TYPE, FileActivity.TYPE_LOGS)
                logsRegister.launch(intent)
                true
            }

            R.id.action_close_app -> {
                TestService.stop()
                lifecycleScope.launch {
                    try {
                                        TestService.awaitStopped()
                    ServiceManager.waitStop()
                } catch (exception: Exception) {
                    Log.e(TAG, "Failed to stop service before closing", exception)
                    return@launch
                }
                finishAffinity()
                android.os.Process.killProcess(android.os.Process.myPid())
                exitProcess(0)
            }
            true
        }

        else -> super.onOptionsItemSelected(item)
    }
}

private fun showDiagnostics() {
    val report = DiagnosticUtils.buildReport(this)
    val padding = (24 * resources.displayMetrics.density).toInt()

    val textView = TextView(this).apply {
        text = report
        setPadding(padding, padding / 2, padding, padding / 2)
    }

    val scrollView = ScrollView(this).apply {
        addView(textView)
    }

    val dialog = AlertDialog.Builder(this)
        .setTitle(R.string.diagnostics)
        .setView(scrollView)
        .setPositiveButton(R.string.diagnostic_copy) { _, _ ->
            ClipboardUtils.copy(this, report, getString(R.string.diagnostics))
        }
        .setNegativeButton(android.R.string.cancel, null)
        .create()

    dialog.setOnShowListener {
        val copyButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val cancelButton = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        copyButton.nextFocusLeftId = cancelButton.id
        copyButton.nextFocusRightId = cancelButton.id
        cancelButton.nextFocusLeftId = copyButton.id
        cancelButton.nextFocusRightId = copyButton.id
        copyButton.requestFocus()
    }
    dialog.show()
}

private fun start() {
    if (TestService.isRunning) {
        Toast.makeText(this, R.string.test_unavailable, Toast.LENGTH_SHORT).show()
        return
    }
    when (getPreferences().mode()) {
        Mode.VPN -> {
            val intentPrepare = VpnService.prepare(this)
            if (intentPrepare != null) {
                vpnRegister.launch(intentPrepare)
            } else {
                ServiceManager.start(this, Mode.VPN)
            }
        }

        Mode.Proxy -> ServiceManager.start(this, Mode.Proxy)
    }
}

private fun stop() {
    ServiceManager.stop()
}

private fun updateStatus() {
    val (status, mode) = appStatus

    Log.i(TAG, "Updating status: $status, $mode")

    val preferences = getPreferences()
    val (ip, port) = preferences.getProxyIpAndPort()

    binding.proxyAddress.text = getString(R.string.proxy_address, ip, port)

    when (status) {
        AppStatus.Halted -> {
            val typedValue = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.colorPrimary, typedValue, true)
            binding.statusButtonCard.setCardBackgroundColor(typedValue.data)
            binding.statusButtonIcon.clearColorFilter()

            when (preferences.mode()) {
                Mode.VPN -> {
                    binding.statusText.setText(R.string.vpn_disconnected)
                }

                Mode.Proxy -> {
                    binding.statusText.setText(R.string.proxy_down)
                }
            }
        }

        AppStatus.Running -> {
            binding.statusButtonCard.setCardBackgroundColor(ContextCompat.getColor(this, R.color.green_active))
            binding.statusButtonIcon.setColorFilter(ContextCompat.getColor(this, android.R.color.white))

            when (mode) {
                Mode.VPN -> {
                    binding.statusText.setText(R.string.vpn_connected)
                }

                Mode.Proxy -> {
                    binding.statusText.setText(R.string.proxy_up)
                }
            }
        }
    }
}
                        private fun updateStrategyButton() {
        binding.cmdButtonsRow.visibility = View.VISIBLE
        binding.strategyButton.visibility = View.VISIBLE

        val prefs = getPreferences()
        val modeTitle = prefs.getString("custom_preset_name", "Быстрое переключение") ?: "Быстрое переключение"
        val currentCmdArgs = prefs.getCmdArgs()

        binding.strategyButtonName.text = modeTitle
        binding.strategyButtonName.visibility = View.VISIBLE
        binding.strategyButtonText.maxLines = 1
        binding.strategyButtonText.text = currentCmdArgs.ifBlank { "Нажмите для смены режима" }
    }

    private fun showStrategyPicker() {
        val options = arrayOf(
            "🚀 Всё вместе (Brawl + YouTube + TG)",
            "🎮 Brawl Stars (Nulls DNS)",
            "📺 YouTube (DPI-обход)",
            "✈️ Telegram (DPI + DNS)",
            "🌐 Весь телефон (DPI + DNS)",
            "🔍 Подбор стратегий (Тест)"
        )

        AlertDialog.Builder(this)
            .setTitle("Быстрое переключение")
            .setItems(options) { dialog, which ->
                when (which) {
                    0 -> applyCustomPreset(
                        name = "Всё вместе (Brawl + YouTube + TG)",
                        cmd = "-s1 -q1 -Y -Ar -s5 -o1+s -At -f-1 -r1+s -As",
                        dns = "176.99.11.77",
                        appListType = "whitelist",
                        apps = setOf(
                            "com.supercell.brawlstars",
                            "com.google.android.youtube",
                            "org.telegram.messenger",
                            "org.telegram.messenger.web",
                            "tw.nekomimi.nekogram"
                        )
                    )
                    1 -> applyCustomPreset(
                        name = "Brawl Stars (Nulls DNS)",
                        cmd = "-o1",
                        dns = "176.99.11.77",
                        appListType = "whitelist",
                        apps = setOf("com.supercell.brawlstars")
                    )
                    2 -> applyCustomPreset(
                        name = "YouTube (DPI-обход)",
                        cmd = "-s1 -q1 -Y -Ar -s5 -o1+s -At -f-1 -r1+s -As",
                        dns = "",
                        appListType = "whitelist",
                        apps = setOf("com.google.android.youtube")
                    )
                    3 -> applyCustomPreset(
                        name = "Telegram (DPI + DNS)",
                        cmd = "-s1 -q1 -Y -Ar -s5 -o1+s -At -f-1 -r1+s -As",
                        dns = "176.99.11.77",
                        appListType = "whitelist",
                        apps = setOf(
                            "org.telegram.messenger",
                            "org.telegram.messenger.web",
                            "tw.nekomimi.nekogram"
                        )
                    )
                    4 -> applyCustomPreset(
                        name = "Весь телефон (DPI + DNS)",
                        cmd = "-s1 -q1 -Y -Ar -s5 -o1+s -At -f-1 -r1+s -As",
                        dns = "176.99.11.77",
                        appListType = "disable",
                        apps = emptySet()
                    )
                    5 -> {
                        startActivity(Intent(this, TestActivity::class.java))
                    }
                }
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applyCustomPreset(
        name: String,
        cmd: String,
        dns: String,
        appListType: String,
        apps: Set<String>
    ) {
        getPreferences().edit {
            putString("custom_preset_name", name)
            putBoolean("byedpi_enable_cmd_settings", true)
            putString("byedpi_cmd_args", cmd)
            putString("dns_ip", dns)
            putString("applist_type", appListType)
            putStringSet("selected_apps", apps)
        }

        updateStrategyButton()
        Toast.makeText(this, "Выбрано: $name", Toast.LENGTH_SHORT).show()

        if (appStatus.first == AppStatus.Running) {
            val mode = getPreferences().mode()
            if (mode == Mode.VPN && VpnService.prepare(this) != null) {
                return
            }
            ServiceManager.restart(this, mode)
        }
    }

    private fun requestBatteryOptimization() {
        val preferences = getPreferences()
        val alreadyRequested = preferences.getBoolean(BATTERY_OPTIMIZATION_REQUESTED, false)

        if (!alreadyRequested && !PermissionUtils.isBatteryOptimizationDisabled(this)) {
            PermissionUtils.requestBatteryOptimization(this)
            preferences.edit { putBoolean(BATTERY_OPTIMIZATION_REQUESTED, true) }
        }
    }
}
