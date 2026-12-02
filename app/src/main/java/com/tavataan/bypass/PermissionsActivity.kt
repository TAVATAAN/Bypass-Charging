package com.tavataan.bypass

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.tavataan.bypass.backend.BackendCategory
import com.tavataan.bypass.backend.NoRootController
import com.tavataan.bypass.backend.PassThroughHelperClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PermissionsActivity : ComponentActivity() {

    private lateinit var switchRoot: Switch
    private lateinit var layoutTutorial: LinearLayout
    private lateinit var switchOpenPanel: Switch
    private lateinit var btnContinue: Button
    private lateinit var tvNoRootSetupDesc: TextView
    private lateinit var tvNoRootSetupStatus: TextView
    private lateinit var layoutNoRootSetupActions: LinearLayout
    private lateinit var btnNoRootShizukuInstall: Button
    private lateinit var btnNoRootShizukuDirect: Button
    private lateinit var btnNoRootAdbExport: Button
    private lateinit var btnNoRootContinue: Button
    private var rootCheckJob: Job? = null
    private var uiInitialized = false
    private var updatingRootSwitch = false
    private var updatingPanelSwitch = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configuración de ventana transparente
        configureEdgeToEdge()

        // --- CORRECCIÓN DEL PARPADEO ---
        // NO llamamos a setContentView todavía. La pantalla está en negro (por el tema).

        lifecycleScope.launch(Dispatchers.Main) {
            RootHandler.init(applicationContext)
            NoRootController.init(applicationContext)
            // 1. Verificación Rápida: ¿El usuario ya terminó el tutorial antes?
            val prefs = getSharedPreferences("AppConfig", Context.MODE_PRIVATE)
            val isSetupCompleted = prefs.getBoolean("SETUP_COMPLETED", false)

            if (isSetupCompleted) {
                val category = NoRootController.getOperationCategory(applicationContext)
                if (category == BackendCategory.NO_ROOT) {
                    val noRootReady = withContext(Dispatchers.IO) {
                        NoRootController.hasAnyNoRootExecutorReady(applicationContext)
                    }
                    if (noRootReady) {
                        goToMain()
                        return@launch
                    }
                } else {
                    // 2. Si ya terminó en Root, verificamos Root en segundo plano y aseguramos sondeo de capacidades
                    val hasRoot = withContext(Dispatchers.IO) {
                        val granted = RootHandler.isRootGranted()
                        if (granted) {
                            RootHandler.ensureCapabilitiesDetected()
                        }
                        granted
                    }

                    if (hasRoot) {
                        goToMain()
                        return@launch
                    }
                }
            }

            // CASO PENDIENTE: O no terminó el tutorial, o perdió el Root/No-Root.
            // Recién ahora "pintamos" la interfaz del tutorial.
            initializeUI()
        }
    }

    override fun onResume() {
        super.onResume()
        if (uiInitialized) {
            if (!switchRoot.isChecked) {
                checkRootAndUpdateUI(userInitiated = false)
            }
            refreshNoRootStatus()
        }
    }

    // Movemos toda la carga de interfaz a esta función separada
    private fun initializeUI() {
        setContentView(R.layout.activity_permissions)
        findViewById<View>(R.id.permissions_scroll_container).applySystemBarInsetsPadding()

        switchRoot = findViewById(R.id.switch_permission_root)
        layoutTutorial = findViewById(R.id.layout_tutorial)
        switchOpenPanel = findViewById(R.id.switch_open_panel)
        btnContinue = findViewById(R.id.btn_continue)
        tvNoRootSetupDesc = findViewById(R.id.tv_no_root_setup_desc)
        tvNoRootSetupStatus = findViewById(R.id.tv_no_root_setup_status)
        layoutNoRootSetupActions = findViewById(R.id.layout_no_root_setup_actions)
        btnNoRootShizukuInstall = findViewById(R.id.btn_no_root_shizuku_install)
        btnNoRootShizukuDirect = findViewById(R.id.btn_no_root_shizuku_direct)
        btnNoRootAdbExport = findViewById(R.id.btn_no_root_adb_export)
        btnNoRootContinue = findViewById(R.id.btn_no_root_continue)
        uiInitialized = true

        setupListeners()
        refreshNoRootStatus()

        // Iniciamos la lógica visual del tutorial
        checkRootAndUpdateUI(userInitiated = false)
    }

    private fun setupListeners() {
        switchRoot.setOnCheckedChangeListener { _, checked ->
            if (updatingRootSwitch) return@setOnCheckedChangeListener
            if (!checked) {
                setRootSwitchState(checked = false, enabled = true)
                return@setOnCheckedChangeListener
            }
            switchRoot.isEnabled = false
            Toast.makeText(this, getString(R.string.toast_requesting_root), Toast.LENGTH_SHORT).show()
            checkRootAndUpdateUI(userInitiated = true)
        }

        switchOpenPanel.setOnCheckedChangeListener { _, _ ->
            if (updatingPanelSwitch) return@setOnCheckedChangeListener
            forceExpandStatusBarRoot()
            Toast.makeText(this, getString(R.string.toast_edit_panel), Toast.LENGTH_LONG).show()

            if (btnContinue.visibility != View.VISIBLE) {
                btnContinue.visibility = View.VISIBLE
                btnContinue.alpha = 0f
                btnContinue.animate().alpha(1f).setDuration(500).start()
            }
        }

        btnContinue.setOnClickListener {
            NoRootController.setOperationCategory(applicationContext, BackendCategory.ROOT)
            val prefs = getSharedPreferences("AppConfig", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("SETUP_COMPLETED", true).apply()
            goToMain()
        }

        btnNoRootShizukuInstall.setOnClickListener {
            btnNoRootShizukuInstall.isEnabled = false
            btnNoRootShizukuInstall.setText(R.string.no_root_helper_installing)
            NoRootSetupHelper.installHelperViaShizuku(this, lifecycleScope) { ok, message ->
                btnNoRootShizukuInstall.isEnabled = true
                btnNoRootShizukuInstall.setText(R.string.no_root_btn_shizuku_install)
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                refreshNoRootStatus()
                if (ok) {
                    NoRootController.setOperationCategory(applicationContext, BackendCategory.NO_ROOT)
                    getSharedPreferences("AppConfig", Context.MODE_PRIVATE)
                        .edit().putBoolean("SETUP_COMPLETED", true).apply()
                    goToMain()
                }
            }
        }

        btnNoRootShizukuDirect.setOnClickListener {
            NoRootSetupHelper.enableDirectShizuku(this) { ok, err ->
                if (ok) {
                    refreshNoRootStatus()
                    getSharedPreferences("AppConfig", Context.MODE_PRIVATE)
                        .edit().putBoolean("SETUP_COMPLETED", true).apply()
                    goToMain()
                } else if (err != null) {
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                }
            }
        }

        btnNoRootAdbExport.setOnClickListener {
            NoRootSetupHelper.exportAndShowAdbDialog(this, lifecycleScope)
        }

        btnNoRootContinue.setOnClickListener {
            NoRootController.setOperationCategory(applicationContext, BackendCategory.NO_ROOT)
            getSharedPreferences("AppConfig", Context.MODE_PRIVATE)
                .edit().putBoolean("SETUP_COMPLETED", true).apply()
            goToMain()
        }
    }

    private fun refreshNoRootStatus() {
        if (!uiInitialized) return
        val helper = PassThroughHelperClient.queryStatus(this)
        val shizukuReady = ShizukuManager.hasShizukuPermission()
        val helperReady = helper.installed && helper.providerReachable && helper.canWrite

        tvNoRootSetupStatus.text = when {
            helperReady -> getString(R.string.no_root_switch_subtitle_ready_helper)
            helper.installed && helper.needsUnstop -> getString(R.string.no_root_switch_subtitle_needs_unstop)
            helper.installed && !helper.canWrite -> getString(R.string.no_root_switch_subtitle_needs_perm)
            shizukuReady -> getString(R.string.no_root_switch_subtitle_ready_shizuku)
            else -> getString(R.string.no_root_switch_subtitle_needs_setup)
        }
        val setupVisibility = if (helperReady) View.GONE else View.VISIBLE
        layoutNoRootSetupActions.visibility = setupVisibility
        tvNoRootSetupDesc.visibility = setupVisibility
        btnNoRootContinue.visibility = if (helperReady || shizukuReady) View.VISIBLE else View.GONE
    }

    private fun setRootSwitchState(checked: Boolean, enabled: Boolean) {
        updatingRootSwitch = true
        try {
            switchRoot.isChecked = checked
        } finally {
            updatingRootSwitch = false
        }
        switchRoot.isEnabled = enabled
    }

    private fun checkRootAndUpdateUI(userInitiated: Boolean) {
        if (rootCheckJob?.isActive == true) return
        switchRoot.isEnabled = false
        rootCheckJob = lifecycleScope.launch(Dispatchers.IO) {
            val hasRoot = RootHandler.isRootGranted()
            if (hasRoot) {
                // Escaneamos en segundo plano si Pass-Through y test_mode están presentes en el sistema
                RootHandler.detectCapabilities(forceRefresh = true)
            }

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                if (hasRoot) {
                    val isSetupCompleted = getSharedPreferences("AppConfig", Context.MODE_PRIVATE)
                        .getBoolean("SETUP_COMPLETED", false)
                    if (isSetupCompleted) {
                        goToMain()
                        return@withContext
                    }

                    // Tiene Root pero falta completar el tutorial
                    setRootSwitchState(checked = true, enabled = false)

                    if (layoutTutorial.visibility != View.VISIBLE) {
                        layoutTutorial.visibility = View.VISIBLE
                        layoutTutorial.alpha = 0f
                        layoutTutorial.animate().alpha(1f).setDuration(500).start()
                    }
                } else {
                    // No tiene Root
                    layoutTutorial.visibility = View.GONE
                    setRootSwitchState(checked = false, enabled = true)
                    if (userInitiated) {
                        Toast.makeText(
                            this@PermissionsActivity,
                            getString(R.string.toast_root_denied),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun forceExpandStatusBarRoot() {
        lifecycleScope.launch(Dispatchers.IO) {
            if (!RootHandler.expandSettings()) {
                withContext(Dispatchers.Main) { expandStatusBarLegacy() }
            }
        }
    }

    private fun expandStatusBarLegacy() {
        try {
            @android.annotation.SuppressLint("WrongConstant")
            val service = getSystemService("statusbar")
            val statusbarManager = Class.forName("android.app.StatusBarManager")
            val expand = statusbarManager.getMethod("expandSettingsPanel")
            expand.invoke(service)
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.toast_manual_panel), Toast.LENGTH_SHORT).show()
        }
    }

    private fun goToMain() {
        val intent = Intent(this, MainActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        startActivity(intent)

        // --- CORRECCIÓN PROFESIONAL DE TRANSICIÓN ---
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            // Para Android 14 (Upside Down Cake) y superiores
            overrideActivityTransition(android.app.Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(android.app.Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            // Para Android 13 y anteriores
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }

        finish()
    }
}
