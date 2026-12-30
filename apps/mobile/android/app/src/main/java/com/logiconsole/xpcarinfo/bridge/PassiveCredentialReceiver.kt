package com.logiconsole.xpcarinfo.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 接收 LSPosed 桥 `XPengLsposedBridge` 的显式广播，缓存官方 App 的 MQTT 凭据。
 *
 * 为什么用广播：ColorOS 的 OplusAppStartupManager 会拦截小鹏友经 ContentProvider
 * 拉起模块进程；而小鹏友进程存活时，模块在官方 App 进程里发一条指定包名的显式广播
 * 即可送达，不触发任何跨 App 组件启动限制，也不需要存储权限。
 *
 * 缓存写入原生 SharedPreferences（key 与 XpengNetModule.readSharedMqttAccount 一致），
 * 进程被杀后仍保留，下次连接 MQTT 时直接复用。
 */
class PassiveCredentialReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_CREDENTIAL = "com.logiconsole.xpcarinfo.action.MQTT_CREDENTIAL"
        const val PREFS = "xpeng"
        const val KEY_CREDENTIAL = "passive.credential.v1"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CREDENTIAL) return
        val json = intent.getStringExtra("json") ?: return
        // 只接受结构像官方凭据的内容，防止脏广播污染缓存。
        if (!json.contains("xmart:app:") || !json.contains("\"password\"")) return
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CREDENTIAL, json)
                .apply()
            Log.i("XpengNet", "passive credential cached from bridge broadcast")
        }.onFailure {
            Log.w("XpengNet", "cache broadcast credential failed: ${it.javaClass.simpleName}")
        }
    }
}
