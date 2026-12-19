package com.quickbubble.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.quickbubble.R
import com.quickbubble.common.RecentAppItem
import com.quickbubble.data.QuickBubblePrefs
import com.quickbubble.data.SystemUiBridge

/**
 * Transparent floating dropdown that displays the user's most recently used apps
 * in exact Android multitasking/Recents order. Selecting an app triggers a native
 * Android App Bubble via the SystemUI LSPosed hook and dismisses immediately.
 */
class PickerActivity : AppCompatActivity() {

    private lateinit var prefs: QuickBubblePrefs
    private lateinit var adapter: RecentAppsAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyText: TextView
    private lateinit var sourceBadge: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_picker)

        prefs = QuickBubblePrefs(this)

        findViewById<View>(R.id.scrim_container).setOnClickListener {
            finishWithoutAnimation()
        }
        findViewById<View>(R.id.dropdown_card).setOnClickListener {
            // Consume taps inside the card
        }

        findViewById<ImageButton>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
            finishWithoutAnimation()
        }

        recyclerView = findViewById(R.id.recent_apps_list)
        progressBar = findViewById(R.id.loading_indicator)
        emptyText = findViewById(R.id.empty_state_text)
        sourceBadge = findViewById(R.id.source_badge)

        adapter = RecentAppsAdapter(this) { item -> onAppPicked(item) }
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        loadRecentApps()
    }

    private fun loadRecentApps() {
        progressBar.visibility = View.VISIBLE
        emptyText.visibility = View.GONE
        recyclerView.visibility = View.GONE

        SystemUiBridge.fetchRecentApps(
            context = this,
            maxItems = prefs.maxRecentItems,
            skipCurrent = prefs.skipCurrentApp
        ) { result ->
            if (isFinishing || isDestroyed) return@fetchRecentApps

            progressBar.visibility = View.GONE
            sourceBadge.text = when (result.source) {
                SystemUiBridge.RecentAppsResult.Source.SYSTEMUI_HOOK -> getString(R.string.source_systemui)
                SystemUiBridge.RecentAppsResult.Source.ROOT_FALLBACK -> getString(R.string.source_root)
                SystemUiBridge.RecentAppsResult.Source.NONE -> getString(R.string.source_inactive)
            }

            if (result.items.isEmpty()) {
                emptyText.visibility = View.VISIBLE
                emptyText.text = result.error ?: getString(R.string.empty_recents)
            } else {
                recyclerView.visibility = View.VISIBLE
                adapter.submitList(result.items)
            }
        }
    }

    private fun onAppPicked(item: RecentAppItem) {
        val appContext = applicationContext
        SystemUiBridge.bubbleApp(
            context = appContext,
            item = item,
            methodOverride = prefs.methodOverride
        ) { result ->
            if (!result.ok) {
                Toast.makeText(
                    appContext,
                    result.error ?: appContext.getString(R.string.bubble_failed_generic),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        finishWithoutAnimation()
    }

    private fun finishWithoutAnimation() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
