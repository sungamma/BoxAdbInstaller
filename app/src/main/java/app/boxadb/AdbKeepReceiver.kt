package app.boxadb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * ADB 保活：装在电视盒子上时使用。
 *
 * 小米国行系统重启/待机会把 ADB 调试关掉，单靠 settings 命令保不住。
 * 本接收器在开机后（以及收到开启指令时）把 ADB 开关重新写回去。
 * 需要 WRITE_SECURE_SETTINGS 权限，由手机端通过 ADB 一次性授予：
 *   pm grant app.boxadb android.permission.WRITE_SECURE_SETTINGS
 */
class AdbKeepReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = context.getSharedPreferences("boxadb", Context.MODE_PRIVATE)
        when (intent?.action) {
            ACTION_KEEP_ON -> {
                prefs.edit().putBoolean(PREF_KEEP_ADB, true).apply()
                enableAdb(context)
            }
            ACTION_KEEP_OFF -> {
                prefs.edit().putBoolean(PREF_KEEP_ADB, false).apply()
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                if (prefs.getBoolean(PREF_KEEP_ADB, false)) {
                    enableAdb(context)
                }
            }
        }
    }

    private fun enableAdb(context: Context) {
        runCatching {
            val resolver = context.contentResolver
            Settings.Global.putInt(resolver, Settings.Global.ADB_ENABLED, 1)
            Settings.Global.putInt(resolver, "development_settings_enabled", 1)
            Settings.Global.putInt(resolver, "adb_wifi_enabled", 1)
        }
    }

    companion object {
        const val ACTION_KEEP_ON = "app.boxadb.KEEP_ADB_ON"
        const val ACTION_KEEP_OFF = "app.boxadb.KEEP_ADB_OFF"
        const val PREF_KEEP_ADB = "keepAdb"
    }
}
