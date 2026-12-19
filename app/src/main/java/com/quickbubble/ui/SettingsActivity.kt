package com.quickbubble.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.quickbubble.R
import com.quickbubble.common.BubbleProtocol
import com.quickbubble.data.QuickBubblePrefs
import com.quickbubble.data.SystemUiBridge
import com.quickbubble.data.XposedServiceBridge
import io.github.libxposed.service.XposedService

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: QuickBubblePrefs
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var serviceDetail: TextView
    private lateinit var diagnosticsOutput: TextView
    private lateinit var btnHotReload: Button
    private lateinit var btnRequestScope: Button

    private var lastDiagnostics: String = ""

    private val serviceListener: (XposedService?) -> Unit = { service ->
        updateServiceUi(service)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = QuickBubblePrefs(this)

        statusTitle = findViewById(R.id.hook_status_title)
        statusDetail = findViewById(R.id.hook_status_detail)
        serviceDetail = findViewById(R.id.xposed_service_detail)
        diagnosticsOutput = findViewById(R.id.diagnostics_output)
        btnHotReload = findViewById(R.id.btn_hot_reload)
        btnRequestScope = findViewById(R.id.btn_request_scope)

        val skipCurrentSwitch = findViewById<MaterialSwitch>(R.id.switch_skip_current)
        skipCurrentSwitch.isChecked = prefs.skipCurrentApp
        skipCurrentSwitch.setOnCheckedChangeListener { _, isChecked ->
            prefs.skipCurrentApp = isChecked
        }

        val methodGroup = findViewById<RadioGroup>(R.id.method_override_group)
        when (prefs.methodOverride) {
            BubbleProtocol.MODE_SHOW_APP_BUBBLE -> methodGroup.check(R.id.radio_show_app_bubble)
            BubbleProtocol.MODE_SHOW_OR_HIDE_APP_BUBBLE -> methodGroup.check(R.id.radio_show_or_hide)
            BubbleProtocol.MODE_CREATE_APP_BUBBLE -> methodGroup.check(R.id.radio_create_bubble)
            BubbleProtocol.MODE_TASK -> methodGroup.check(R.id.radio_task_mode)
            else -> methodGroup.check(R.id.radio_auto)
        }
        methodGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.radio_show_app_bubble -> BubbleProtocol.MODE_SHOW_APP_BUBBLE
                R.id.radio_show_or_hide -> BubbleProtocol.MODE_SHOW_OR_HIDE_APP_BUBBLE
                R.id.radio_create_bubble -> BubbleProtocol.MODE_CREATE_APP_BUBBLE
                R.id.radio_task_mode -> BubbleProtocol.MODE_TASK
                else -> BubbleProtocol.MODE_AUTO
            }
            prefs.methodOverride = mode
            // Also sync to API 102 RemotePreferences so external Tasker broadcasts use this strategy
            XposedServiceBridge.syncRemoteMethodOverride(mode)
        }

        findViewById<Button>(R.id.btn_open_picker).setOnClickListener {
            startActivity(Intent(this, PickerActivity::class.java))
        }

        findViewById<Button>(R.id.btn_pin_shortcut).setOnClickListener {
            pinPickerShortcut()
        }

        btnHotReload.setOnClickListener {
            triggerHotReload()
        }

        btnRequestScope.setOnClickListener {
            XposedServiceBridge.requestSystemUiScope { approved, message ->
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                if (approved) {
                    updateServiceUi(XposedServiceBridge.currentService)
                }
            }
        }

        findViewById<Button>(R.id.btn_refresh_inspect).setOnClickListener {
            updateServiceUi(XposedServiceBridge.currentService)
            runInspect()
        }

        findViewById<Button>(R.id.btn_copy_diagnostics).setOnClickListener {
            copyToClipboard("QuickBubble Diagnostics", lastDiagnostics)
        }

        findViewById<Button>(R.id.btn_copy_tasker_intent).setOnClickListener {
            val taskerSnippet = """
                Action: ${BubbleProtocol.ACTION_BUBBLE_APP}
                Package: ${BubbleProtocol.SYSTEMUI_PACKAGE}
                Extra 1: ${BubbleProtocol.EXTRA_PACKAGE}:%selected_package
                Target: Broadcast Receiver
            """.trimIndent()
            copyToClipboard("Tasker Send Intent", taskerSnippet)
        }

        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "2.0.0"
        } catch (_: Throwable) {
            "2.0.0"
        }
        findViewById<TextView>(R.id.about_version_author).text =
            getString(R.string.about_version_author, versionName)

        findViewById<Button>(R.id.btn_open_github).setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.about_github_url))))
            } catch (_: Throwable) {
                copyToClipboard("GitHub URL", getString(R.string.about_github_url))
            }
        }

        XposedServiceBridge.addListener(serviceListener)
        runInspect()
    }

    override fun onDestroy() {
        XposedServiceBridge.removeListener(serviceListener)
        super.onDestroy()
    }

    private fun updateServiceUi(service: XposedService?) {
        serviceDetail.text = XposedServiceBridge.formatServiceSummary(service)
        btnHotReload.isEnabled = service != null && service.apiVersion >= XposedService.API_102

        val needsScope = service != null && try {
            BubbleProtocol.SYSTEMUI_PACKAGE !in service.scope
        } catch (_: Throwable) {
            false
        }
        btnRequestScope.visibility = if (needsScope) View.VISIBLE else View.GONE

        if (service != null) {
            // Keep RemotePreferences in sync whenever service binds
            XposedServiceBridge.syncRemoteMethodOverride(prefs.methodOverride)
        }
    }

    private fun triggerHotReload() {
        btnHotReload.isEnabled = false
        btnHotReload.text = getString(R.string.hot_reloading)

        XposedServiceBridge.hotReloadRunningTargets { succeeded, summary ->
            if (isFinishing || isDestroyed) return@hotReloadRunningTargets
            btnHotReload.isEnabled = true
            btnHotReload.text = getString(R.string.btn_hot_reload)
            Toast.makeText(this, summary, Toast.LENGTH_LONG).show()
            updateServiceUi(XposedServiceBridge.currentService)
            if (succeeded) {
                runInspect()
            }
        }
    }

    private fun runInspect() {
        statusTitle.text = getString(R.string.status_checking)
        statusDetail.text = getString(R.string.status_checking_detail)

        SystemUiBridge.inspectHook(this) { result ->
            if (isFinishing || isDestroyed) return@inspectHook

            if (result.hooked) {
                statusTitle.text = getString(R.string.status_active)
                val fwSummary = if (result.frameworkName.isNotEmpty()) {
                    "${result.frameworkName} (API ${result.apiVersion}) • Hot-reload gen #${result.reloadGeneration}"
                } else {
                    "API ${result.apiVersion} • Gen #${result.reloadGeneration}"
                }
                statusDetail.text = getString(
                    R.string.status_active_detail_v2,
                    result.androidRelease,
                    result.sdkInt,
                    fwSummary
                )
            } else {
                statusTitle.text = getString(R.string.status_inactive)
                statusDetail.text = getString(R.string.status_inactive_detail)
            }

            val svcHeader = XposedServiceBridge.formatServiceSummary(XposedServiceBridge.currentService)
            lastDiagnostics = buildString {
                appendLine("Android ${result.androidRelease} (API ${result.sdkInt})")
                appendLine("Hooked: ${result.hooked} | Active hooks: ${result.activeHooks} | Reload gen: #${result.reloadGeneration}")
                appendLine(svcHeader)
                appendLine()
                append(result.diagnostics)
            }
            diagnosticsOutput.text = lastDiagnostics
        }
    }

    private fun pinPickerShortcut() {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
            Toast.makeText(this, R.string.pin_not_supported, Toast.LENGTH_SHORT).show()
            return
        }
        val launchIntent = Intent(this, PickerActivity::class.java).apply {
            action = BubbleProtocol.ACTION_PICK_RECENT_APP
        }
        val shortcut = ShortcutInfoCompat.Builder(this, "quickbubble_recent_picker")
            .setShortLabel(getString(R.string.shortcut_label))
            .setLongLabel(getString(R.string.shortcut_long_label))
            .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
            .setIntent(launchIntent)
            .build()
        ShortcutManagerCompat.requestPinShortcut(this, shortcut, null)
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, getString(R.string.copied_toast, label), Toast.LENGTH_SHORT).show()
    }
}
