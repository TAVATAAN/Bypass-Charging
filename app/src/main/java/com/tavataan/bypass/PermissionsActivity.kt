package com.tavataan.bypass

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PermissionsActivity : ComponentActivity() {

    private lateinit var switchRoot: Switch
    private lateinit var layoutTutorial: LinearLayout
    private lateinit var switchOpenPanel: Switch
    private lateinit var btnContinue: Button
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
            // 1. Verificación Rápida: ¿El usuario ya terminó el tutorial antes?
            val prefs = getSharedPreferences("AppConfig", Context.MODE_PRIVATE)
            val isSetupCompleted = prefs.getBoolean("SETUP_COMPLETED", false)

            if (isSetupCompleted) {
                // 2. Si ya terminó, verificamos Root en segundo plano y aseguramos sondeo de capacidades (ej. actualización desde v1.5)
                val hasRoot = withContext(Dispatchers.IO) {
                    val granted = RootHandler.isRootGranted()
                    if (granted) {
                        RootHandler.ensureCapabilitiesDetected()
                    }
                    granted
                }

                if (hasRoot) {
                    // CASO PERFECTO: Tiene todo listo.
                    // Saltamos directo sin mostrar NADA de esta pantalla.
                    goToMain()
                    return@launch
                }
            }

            // CASO PENDIENTE: O no terminó el tutorial, o perdió el Root.
            // Recién ahora "pintamos" la interfaz del tutorial.
            initializeUI()
        }
    }

    override fun onResume() {
        super.onResume()
        if (uiInitialized && !switchRoot.isChecked) {
            checkRootAndUpdateUI(userInitiated = false)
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
        uiInitialized = true

        setupListeners()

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
            val prefs = getSharedPreferences("AppConfig", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("SETUP_COMPLETED", true).apply()
            goToMain()
        }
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
