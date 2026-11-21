package com.tavataan.bypass

import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.service.quicksettings.TileService
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    companion object {
        private val MONOSPACE_TECH_TERMS = setOf(
            "pass_through",
            "sdhms",
            "test_mode",
            "sec_battery",
            "BYPASS_MODE",
            "CV_MODE",
            "CHARGING_OFF"
        )
    }

    private data class ModeRowUi(
        val mode: RootHandler.BypassMode,
        val row: View,
        val label: TextView,
        val subtitle: TextView,
        val defaultSubtitleRes: Int,
        val toggle: Switch,
        var currentActive: Boolean? = null,
        var blockReason: RootHandler.ActivationBlockReason? = null
    )

    private lateinit var cardExternalConflict: LinearLayout
    private lateinit var tvConflictMessage: TextView
    private lateinit var btnDismissConflict: Button
    private lateinit var rowPassThrough: View
    private lateinit var rowTestMode: View
    private lateinit var dividerBypassModes: View
    private lateinit var switchPassThrough: Switch
    private lateinit var switchTestMode: Switch
    private lateinit var passThroughRowUi: ModeRowUi
    private lateinit var testModeRowUi: ModeRowUi
    private lateinit var tvNoBypassMethod: TextView
    private lateinit var cardShortcutMode: LinearLayout
    private lateinit var rgShortcutMode: RadioGroup
    private lateinit var rbShortcutPassThrough: RadioButton
    private lateinit var rbShortcutTestMode: RadioButton
    private lateinit var textHealth: TextView
    private lateinit var textCurrent: TextView
    private lateinit var textInfo: TextView

    private var monitorJob: Job? = null
    private var toggleJob: Job? = null
    private var shortcutSyncJob: Job? = null
    private var activeToast: Toast? = null
    private var lastBatteryPercent: Int? = null
    private var resumed = false
    private var updatingSwitches = false
    private var updatingShortcutSelection = false
    private var positiveColor: Int = 0
    private var negativeColor: Int = 0
    private var warningColor: Int = 0
    private var defaultSubtitleColor: Int = 0
    private var unavailableTextColor: Int = 0
    private var docSectionTitleColor: Int = 0
    private var docKeyColor: Int = 0
    private var docBulletColor: Int = 0
    private var docCodeColor: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RootHandler.init(applicationContext)
        configureEdgeToEdge()
        setContentView(R.layout.activity_main)

        positiveColor = getColor(R.color.oneui_positive)
        negativeColor = getColor(R.color.oneui_negative)
        warningColor = getColor(R.color.oneui_warning)
        defaultSubtitleColor = getColor(R.color.oneui_text_secondary)
        unavailableTextColor = getColor(R.color.oneui_text_tertiary)
        docSectionTitleColor = getColor(R.color.oneui_doc_section_title)
        docKeyColor = getColor(R.color.oneui_doc_key)
        docBulletColor = getColor(R.color.oneui_doc_bullet)
        docCodeColor = getColor(R.color.oneui_doc_code)

        findViewById<View>(R.id.main_scroll_container).applySystemBarInsetsPadding()

        cardExternalConflict = findViewById(R.id.card_external_conflict)
        tvConflictMessage = findViewById(R.id.tv_conflict_message)
        btnDismissConflict = findViewById(R.id.btn_dismiss_conflict)
        btnDismissConflict.setOnClickListener {
            RootHandler.dismissExternalConflict()
            updateConflictBanner()
        }

        rowPassThrough = findViewById(R.id.row_pass_through)
        rowTestMode = findViewById(R.id.row_test_mode)
        dividerBypassModes = findViewById(R.id.divider_bypass_modes)
        switchPassThrough = findViewById(R.id.switch_pass_through)
        switchTestMode = findViewById(R.id.switch_test_mode)
        passThroughRowUi = ModeRowUi(
            mode = RootHandler.BypassMode.PASS_THROUGH,
            row = rowPassThrough,
            label = findViewById(R.id.tv_pass_through_label),
            subtitle = findViewById(R.id.tv_pass_through_subtitle),
            defaultSubtitleRes = R.string.pass_through_subtitle,
            toggle = switchPassThrough
        )
        testModeRowUi = ModeRowUi(
            mode = RootHandler.BypassMode.LEGACY_TEST_MODE,
            row = rowTestMode,
            label = findViewById(R.id.tv_test_mode_label),
            subtitle = findViewById(R.id.tv_test_mode_subtitle),
            defaultSubtitleRes = R.string.test_mode_subtitle,
            toggle = switchTestMode
        )
        tvNoBypassMethod = findViewById(R.id.tv_no_bypass_method)
        cardShortcutMode = findViewById(R.id.card_shortcut_mode)
        rgShortcutMode = findViewById(R.id.rg_shortcut_mode)
        rbShortcutPassThrough = findViewById(R.id.rb_shortcut_pass_through)
        rbShortcutTestMode = findViewById(R.id.rb_shortcut_test_mode)
        textHealth = findViewById(R.id.tv_battery_health)
        textCurrent = findViewById(R.id.tv_battery_current)
        textInfo = findViewById(R.id.tv_info_details)

        switchPassThrough.isEnabled = false
        switchTestMode.isEnabled = false
        val cachedCaps = RootHandler.getCachedCapabilities()
        if (cachedCaps != null) {
            applyCapabilities(cachedCaps)
        } else {
            updateDetailsCard(null)
        }
        updateConflictBanner()

        bindModeRow(passThroughRowUi)
        bindModeRow(testModeRowUi)
        rgShortcutMode.setOnCheckedChangeListener { _, checkedId ->
            if (updatingShortcutSelection) return@setOnCheckedChangeListener
            val targetMode = if (checkedId == R.id.rb_shortcut_test_mode) {
                RootHandler.BypassMode.LEGACY_TEST_MODE
            } else {
                RootHandler.BypassMode.PASS_THROUGH
            }
            RootHandler.setShortcutMode(targetMode)
            refreshShortcutsFromSystem()
        }

        Toast.makeText(this, getString(R.string.tip_toast), Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (toggleJob?.isActive != true) startMonitor()
    }

    override fun onPause() {
        resumed = false
        monitorJob?.cancel()
        monitorJob = null
        super.onPause()
    }

    private fun startMonitor() {
        monitorJob?.cancel()
        monitorJob = lifecycleScope.launch {
            if (!RootHandler.isRootGranted()) {
                startActivity(Intent(this@MainActivity, PermissionsActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                })
                finish()
                return@launch
            }
            val caps = RootHandler.detectCapabilities(forceRefresh = true)
            applyCapabilities(caps)

            RootHandler.syncAndSanitizeState()
            updateConflictBanner()

            val health = RootHandler.getBatteryHealthData()
            textHealth.text = if (health == null) getString(R.string.error_battery)
            else getString(R.string.health_label, health.first, health.second)
            textHealth.setTextColor(
                when {
                    health == null -> negativeColor
                    health.first > 80 -> positiveColor
                    else -> warningColor
                }
            )

            while (isActive) {
                val snapshot = RootHandler.getDualSnapshot()
                if (snapshot.passThroughActive == true) {
                    if (cardExternalConflict.visibility == View.VISIBLE) {
                        RootHandler.dismissExternalConflict()
                        updateConflictBanner()
                    }
                } else if (
                    snapshot.passThroughActive == false &&
                    RootHandler.hasActivePassThroughSession()
                ) {
                    RootHandler.syncAndSanitizeState()
                    updateConflictBanner()
                    refreshShortcutsFromSystem()
                }
                textCurrent.text = snapshot.currentMa?.let { getString(R.string.current_label, "$it mA") }
                    ?: getString(R.string.current_empty)
                textCurrent.setTextColor(
                    when {
                        snapshot.currentMa == null -> unavailableTextColor
                        snapshot.currentMa < 0 -> negativeColor
                        else -> positiveColor
                    }
                )
                showDualState(snapshot)
                delay(1000)
            }
        }
    }

    private fun bindModeRow(ui: ModeRowUi) {
        ui.toggle.setOnCheckedChangeListener { buttonView, checked ->
            if (updatingSwitches) return@setOnCheckedChangeListener
            val blocked = ui.blockReason
            if (checked && ui.currentActive == false && blocked != null) {
                updatingSwitches = true
                try {
                    buttonView.isChecked = false
                    buttonView.jumpDrawablesToCurrentState()
                } finally {
                    updatingSwitches = false
                }
                showBlockedToast(ui.mode, blocked, lastBatteryPercent)
                return@setOnCheckedChangeListener
            }
            toggleBypass(ui.mode, checked)
        }
        ui.row.setOnClickListener {
            if (toggleJob?.isActive == true || ui.currentActive == null) return@setOnClickListener
            val blocked = ui.blockReason
            if (ui.currentActive == false && blocked != null) {
                showBlockedToast(ui.mode, blocked, lastBatteryPercent)
            } else {
                ui.toggle.toggle()
            }
        }
    }

    private fun updateDetailsCard(caps: RootHandler.Capabilities?) {
        val infoRes = when {
            caps == null -> R.string.info_html
            caps.hasPassThrough && caps.hasTestMode -> R.string.info_html_both
            caps.hasPassThrough -> R.string.info_html_pass_through
            caps.hasTestMode -> R.string.info_html_test_mode
            else -> R.string.info_html
        }
        textInfo.text = buildStyledDetailsSpannable(getString(infoRes))
    }

    private fun buildStyledDetailsSpannable(rawHtml: String): CharSequence {
        val parsed = Html.fromHtml(rawHtml, Html.FROM_HTML_MODE_COMPACT)
        val ssb = SpannableStringBuilder(parsed)

        while (ssb.isNotEmpty() && ssb[0].isWhitespace()) {
            ssb.delete(0, 1)
        }
        while (ssb.isNotEmpty() && ssb[ssb.length - 1].isWhitespace()) {
            ssb.delete(ssb.length - 1, ssb.length)
        }

        // Insert a 6dp vertical breathing gap between consecutive bullet points
        for (i in ssb.length - 2 downTo 1) {
            if (ssb[i] == '\n' && ssb[i - 1] != '\n' && ssb[i + 1] == '•') {
                ssb.insert(i + 1, "\n")
                ssb.setSpan(
                    AbsoluteSizeSpan(6, true),
                    i + 1,
                    i + 2,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }

        val styleSpans = ssb.getSpans(0, ssb.length, StyleSpan::class.java)
        for (span in styleSpans) {
            val start = ssb.getSpanStart(span)
            val end = ssb.getSpanEnd(span)
            if (start < 0 || end <= start) continue

            when (span.style) {
                Typeface.BOLD -> {
                    val prevNewline = ssb.lastIndexOf('\n', start - 1)
                    val lineStart = if (prevNewline < 0) 0 else prevNewline + 1
                    val linePrefix = ssb.subSequence(lineStart, start).toString().trim()
                    if (linePrefix.isEmpty()) {
                        // Section Heading (e.g., "1. Modo nativo...", "Beneficios", "Seguridad...")
                        ssb.setSpan(
                            ForegroundColorSpan(docSectionTitleColor),
                            start,
                            end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        ssb.setSpan(
                            RelativeSizeSpan(1.12f),
                            start,
                            end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        ssb.setSpan(
                            TypefaceSpan("sans-serif-medium"),
                            start,
                            end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    } else {
                        // Bullet Key (e.g., "Funcionamiento:") or inline highlight ("USB-PD PPS")
                        ssb.setSpan(
                            ForegroundColorSpan(docKeyColor),
                            start,
                            end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        ssb.setSpan(
                            TypefaceSpan("sans-serif-medium"),
                            start,
                            end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
                Typeface.ITALIC -> {
                    val token = ssb.subSequence(start, end).toString().trim()
                    ssb.setSpan(
                        ForegroundColorSpan(docCodeColor),
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    if (token in MONOSPACE_TECH_TERMS) {
                        ssb.removeSpan(span)
                        ssb.setSpan(
                            TypefaceSpan("monospace"),
                            start,
                            end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        ssb.setSpan(
                            RelativeSizeSpan(0.95f),
                            start,
                            end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
            }
        }

        // Style inline CHARGING_OFF in monospace as well
        val fullText = ssb.toString()
        var searchIndex = 0
        while (true) {
            val idx = fullText.indexOf("CHARGING_OFF", searchIndex)
            if (idx < 0) break
            val endIdx = idx + "CHARGING_OFF".length
            ssb.setSpan(
                ForegroundColorSpan(docCodeColor),
                idx,
                endIdx,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            ssb.setSpan(
                TypefaceSpan("monospace"),
                idx,
                endIdx,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            ssb.setSpan(
                RelativeSizeSpan(0.95f),
                idx,
                endIdx,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            searchIndex = endIdx
        }

        // Style bullet dots (•) in peripheral gray and apply hanging indent to bullet paragraphs
        val hangingIndentPx = (11f * resources.displayMetrics.density).toInt()
        var lineStart = 0
        while (lineStart < ssb.length) {
            val nextNewline = fullText.indexOf('\n', lineStart)
            val lineEnd = if (nextNewline < 0) ssb.length else nextNewline
            if (lineStart < lineEnd && ssb[lineStart] == '•') {
                ssb.setSpan(
                    ForegroundColorSpan(docBulletColor),
                    lineStart,
                    lineStart + 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                ssb.setSpan(
                    LeadingMarginSpan.Standard(0, hangingIndentPx),
                    lineStart,
                    lineEnd,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            if (nextNewline < 0) break
            lineStart = nextNewline + 1
        }

        return ssb
    }

    private fun applyCapabilities(caps: RootHandler.Capabilities) {
        rowPassThrough.visibility = if (caps.hasPassThrough) View.VISIBLE else View.GONE
        rowTestMode.visibility = if (caps.hasTestMode) View.VISIBLE else View.GONE
        val bothAvailable = caps.hasPassThrough && caps.hasTestMode
        dividerBypassModes.visibility = if (bothAvailable) View.VISIBLE else View.GONE
        cardShortcutMode.visibility = if (bothAvailable) View.VISIBLE else View.GONE
        tvNoBypassMethod.visibility = if (!caps.hasPassThrough && !caps.hasTestMode) View.VISIBLE else View.GONE
        updateDetailsCard(caps)

        if (bothAvailable) {
            updatingShortcutSelection = true
            try {
                if (RootHandler.getShortcutMode() == RootHandler.BypassMode.LEGACY_TEST_MODE) {
                    rbShortcutTestMode.isChecked = true
                } else {
                    rbShortcutPassThrough.isChecked = true
                }
            } finally {
                updatingShortcutSelection = false
            }
        }
    }

    private fun showDualState(snapshot: RootHandler.DualSnapshot) {
        lastBatteryPercent = snapshot.powerStatus.batteryPercent
        updatingSwitches = true
        try {
            applyRowState(passThroughRowUi, snapshot.passThroughActive, snapshot.powerStatus)
            applyRowState(testModeRowUi, snapshot.testModeActive, snapshot.powerStatus)
        } finally {
            updatingSwitches = false
        }
    }

    private fun applyRowState(
        ui: ModeRowUi,
        active: Boolean?,
        power: RootHandler.PowerStatus
    ) {
        ui.currentActive = active
        val reason = if (active == false) {
            RootHandler.evaluateActivationBlock(ui.mode, currentActive = false, enable = true, power)
        } else {
            null
        }
        ui.blockReason = reason

        if (active != null) ui.toggle.isChecked = active
        ui.toggle.isEnabled = active != null

        when {
            active == null -> {
                ui.label.alpha = 0.5f
                ui.toggle.alpha = 0.5f
                ui.subtitle.alpha = 0.5f
                ui.subtitle.setTextColor(defaultSubtitleColor)
                ui.subtitle.text = getString(ui.defaultSubtitleRes)
            }
            active == false && reason != null -> {
                ui.label.alpha = 0.5f
                ui.toggle.alpha = 0.5f
                ui.subtitle.alpha = 0.9f
                ui.subtitle.setTextColor(warningColor)
                ui.subtitle.text = formatInlineBlockSubtitle(reason, power.batteryPercent)
            }
            active == true &&
                power.batteryPercent != null &&
                power.batteryPercent < RootHandler.MIN_BYPASS_BATTERY_PERCENT -> {
                ui.label.alpha = 1f
                ui.toggle.alpha = 1f
                ui.subtitle.alpha = 1f
                ui.subtitle.setTextColor(warningColor)
                ui.subtitle.text = getString(
                    R.string.subtitle_active_low_battery,
                    power.batteryPercent,
                    RootHandler.MIN_BYPASS_BATTERY_PERCENT
                )
            }
            active == true && ui.mode == RootHandler.BypassMode.PASS_THROUGH -> {
                ui.label.alpha = 1f
                ui.toggle.alpha = 1f
                ui.subtitle.alpha = 1f
                when (power.passThroughHardwareState) {
                    RootHandler.PassThroughHardwareState.ADJUSTING_PPS -> {
                        ui.subtitle.setTextColor(warningColor)
                        ui.subtitle.text = getString(R.string.pass_through_subtitle_adjusting)
                    }
                    RootHandler.PassThroughHardwareState.BYPASS_ACTIVE -> {
                        ui.subtitle.setTextColor(positiveColor)
                        ui.subtitle.text = getString(R.string.pass_through_subtitle_bypass_active)
                    }
                    null -> {
                        ui.subtitle.setTextColor(defaultSubtitleColor)
                        ui.subtitle.text = getString(ui.defaultSubtitleRes)
                    }
                }
            }
            else -> {
                ui.label.alpha = 1f
                ui.toggle.alpha = 1f
                ui.subtitle.alpha = 1f
                ui.subtitle.setTextColor(defaultSubtitleColor)
                ui.subtitle.text = getString(ui.defaultSubtitleRes)
            }
        }
    }

    private fun formatInlineBlockSubtitle(
        reason: RootHandler.ActivationBlockReason,
        batteryPercent: Int?
    ): String = when (reason) {
        RootHandler.ActivationBlockReason.NO_CHARGER -> getString(R.string.subtitle_blocked_no_charger)
        RootHandler.ActivationBlockReason.WIRELESS_CHARGING -> getString(R.string.subtitle_blocked_wireless)
        RootHandler.ActivationBlockReason.PPS_REQUIRED -> getString(R.string.subtitle_blocked_pps_required)
        RootHandler.ActivationBlockReason.LOW_BATTERY -> getString(
            R.string.subtitle_blocked_low_battery,
            batteryPercent ?: 0,
            RootHandler.MIN_BYPASS_BATTERY_PERCENT
        )
    }

    private fun showBlockedToast(
        targetMode: RootHandler.BypassMode,
        reason: RootHandler.ActivationBlockReason,
        batteryPercent: Int?
    ) {
        showToastMessage(
            RootHandler.formatActivationBlockMessage(
                context = this,
                targetMode = targetMode,
                reason = reason,
                batteryPercent = batteryPercent
            )
        )
    }

    private fun showToastMessage(message: String) {
        activeToast?.cancel()
        activeToast = Toast.makeText(this, message, Toast.LENGTH_LONG).also { it.show() }
    }

    private fun toggleBypass(targetMode: RootHandler.BypassMode, enable: Boolean) {
        if (toggleJob?.isActive == true) return
        monitorJob?.cancel()
        switchPassThrough.isEnabled = false
        switchTestMode.isEnabled = false
        toggleJob = lifecycleScope.launch {
            try {
                val result = RootHandler.setBypass(enable, targetMode)
                val snapshot = RootHandler.getDualSnapshot()
                showDualState(snapshot)
                if (targetMode == RootHandler.BypassMode.PASS_THROUGH) {
                    updateConflictBanner()
                }
                val shortcutActive = RootHandler.resolveShortcutActive(snapshot)
                BypassWidgetProvider.renderAll(applicationContext, shortcutActive)
                TileService.requestListeningState(
                    applicationContext,
                    ComponentName(applicationContext, BypassTileService::class.java)
                )
                if (result.blockedReason != null) {
                    showBlockedToast(targetMode, result.blockedReason, result.batteryPercent)
                } else if (!result.success) {
                    showToastMessage(getString(R.string.bypass_error_root))
                }
            } finally {
                if (resumed && isActive) startMonitor()
            }
        }
    }

    private fun updateConflictBanner() {
        val conflict = RootHandler.getExternalPassThroughConflict(this)
        if (conflict == null) {
            cardExternalConflict.visibility = View.GONE
            return
        }
        cardExternalConflict.visibility = View.VISIBLE
        val pkg = conflict.packageName
        tvConflictMessage.text = if (pkg != null) {
            val target = if (!conflict.appLabel.isNullOrBlank()) {
                "${conflict.appLabel} ($pkg)"
            } else {
                pkg
            }
            getString(R.string.conflict_banner_body_pkg, target)
        } else {
            getString(R.string.conflict_banner_body_unknown)
        }
    }

    private fun refreshShortcutsFromSystem() {
        shortcutSyncJob?.cancel()
        shortcutSyncJob = lifecycleScope.launch {
            val active = RootHandler.getBypassState()
            BypassWidgetProvider.renderAll(applicationContext, active)
            TileService.requestListeningState(
                applicationContext,
                ComponentName(applicationContext, BypassTileService::class.java)
            )
        }
    }
}
