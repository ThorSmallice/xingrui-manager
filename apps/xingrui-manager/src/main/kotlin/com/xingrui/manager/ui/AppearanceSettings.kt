package com.xingrui.manager.ui

import android.app.Application
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Stable preference values; unknown values fall back to the device theme. */
enum class ThemeMode(val value: String, val label: String, val description: String) {
    SYSTEM("system", "跟随系统", "随系统的浅色、深色主题自动切换"),
    DAY("day", "日间", "白底黑字，适合明亮环境"),
    NIGHT("night", "夜间", "黑底白字，减少暗处的屏幕亮度");

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        DAY -> false
        NIGHT -> true
    }

    companion object {
        const val PREFERENCE_KEY = "appearance_theme"
        fun fromPreference(value: String?): ThemeMode = entries.firstOrNull { it.value == value } ?: SYSTEM
    }
}

class AppearanceViewModel(app: Application) : AndroidViewModel(app) {
    private val preferences = app.getSharedPreferences("xingrui", 0)
    private val _mode = MutableStateFlow(readMode())
    val mode = _mode.asStateFlow()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == ThemeMode.PREFERENCE_KEY) _mode.value = readMode()
    }

    init { preferences.registerOnSharedPreferenceChangeListener(listener) }

    private fun readMode() = ThemeMode.fromPreference(preferences.getString(ThemeMode.PREFERENCE_KEY, null))

    fun select(mode: ThemeMode) {
        _mode.value = mode
        preferences.edit().putString(ThemeMode.PREFERENCE_KEY, mode.value).apply()
    }

    override fun onCleared() {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
        super.onCleared()
    }
}

val LocalThemeMode = compositionLocalOf { ThemeMode.SYSTEM }
val LocalSelectThemeMode = compositionLocalOf<(ThemeMode) -> Unit> { {} }
val LocalRequestRuntimePermission = compositionLocalOf<(String) -> Unit> { {} }

@Composable
fun AppearanceButton(modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    ActionButton("主题 · ${LocalThemeMode.current.label}", { open = true }, modifier.testTag("appearance-button"))
    if (open) AppearanceDialog { open = false }
}

@Composable
private fun AppearanceDialog(onDismiss: () -> Unit) {
    val current = LocalThemeMode.current
    val select = LocalSelectThemeMode.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("主题") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("选择显示主题，立即应用并自动保存。", color = Alive.Muted)
                Column(Modifier.fillMaxWidth().selectableGroup()) {
                    listOf(ThemeMode.DAY, ThemeMode.NIGHT, ThemeMode.SYSTEM).forEach { mode ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                                .testTag("theme-mode-${mode.value}")
                                .selectable(selected = current == mode, role = Role.RadioButton, onClick = { select(mode) })
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = current == mode, onClick = null)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(mode.label, style = MaterialTheme.typography.titleMedium)
                                Text(mode.description, style = MaterialTheme.typography.bodySmall, color = Alive.Muted)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("appearance-done")) { Text("完成") } },
    )
}
