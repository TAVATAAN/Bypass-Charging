package com.tavataan.bypass

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.Switch
import androidx.activity.ComponentActivity

class WidgetConfigActivity : ComponentActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureEdgeToEdge()

        // Si el usuario sale sin guardar, cancelamos la creación del widget
        setResult(Activity.RESULT_CANCELED)
        setContentView(R.layout.activity_widget_config)
        findViewById<View>(R.id.widget_config_scroll_container).applySystemBarInsetsPadding()

        // Obtener el ID del widget que se está configurando
        val extras = intent.extras
        if (extras != null) {
            appWidgetId = extras.getInt(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID
            )
        }

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val switchDynamic = findViewById<Switch>(R.id.switch_dynamic_color)
        val btnSave = findViewById<Button>(R.id.btn_save_widget)

        // Leer si ya tenía guardada la preferencia
        val prefs = getSharedPreferences("WidgetPrefs", Context.MODE_PRIVATE)
        switchDynamic.isChecked = prefs.getBoolean("dynamic_$appWidgetId", false)

        btnSave.setOnClickListener {
            // Guardamos la configuración elegida para ESTE widget específico
            prefs.edit().putBoolean("dynamic_$appWidgetId", switchDynamic.isChecked).apply()

            // Repintamos el widget con el nuevo fondo
            BypassWidgetProvider.updateAllWidgets(this)

            // Le decimos a Android que todo salió bien y creamos el widget
            val resultValue = Intent().apply { putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId) }
            setResult(Activity.RESULT_OK, resultValue)
            finish()
        }
    }
}
