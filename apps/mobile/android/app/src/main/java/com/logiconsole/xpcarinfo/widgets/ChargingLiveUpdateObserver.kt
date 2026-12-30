package com.logiconsole.xpcarinfo.widgets

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Log
import com.logiconsole.xpcarinfo.MainActivity
import com.logiconsole.xpcarinfo.R
import org.json.JSONObject

/**
 * 充电进度 Live Updates（Android 16+ / ColorOS 流体云）。
 *
 * 数据源直接复用 JS 侧已经落盘的 `widget.snapshot`：`App.tsx` 每次收到 `st=19`
 * 车况就会调 `publishWidgetSnapshot()` → `widget-bridge.ts` 的 `snapshotFields()`，
 * 里面已经按 `instant.charge.time_to_complete_charge_min > 0` 算好了
 * `isCharging` / `chargeRemainMin` / `soc`。所以这里一行 JS / 协议代码都不用碰，
 * 只要监听这份快照的变化，把充电态翻译成 promoted ongoing 通知即可。
 *
 * 为什么不用另起前台服务：App 已有常驻的 `BleKeepAliveService` 抬住进程，
 * MQTT 订阅随进程存活，快照会持续更新；进程一死则 `updatedAt` 停止走动，
 * 由 [FRESH_MS] 兜底撤卡，绝不留下「假充电中」。
 */
object ChargingLiveUpdateObserver {
    private const val TAG = "XpengChargeLive"
    private const val CHANNEL_ID = "xpeng_charging_live"
    private const val NOTIFICATION_ID = 0x5A1C

    /** 快照超过这个时间没更新就撤卡（进程被杀 / 断网 / 退出登录）。 */
    private const val FRESH_MS = 90_000L

    /** 必须静态持有，否则 SharedPreferences 监听器会被 GC 回收。 */
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var lastKey: String? = null

    fun start(app: Application) {
        val prefs = app.getSharedPreferences(WidgetSnapshot.PREFS, Context.MODE_PRIVATE)
        ensureChannel(app)
        // 进程重启先清掉上次可能残留的胶囊，再由 sync 决定是否重新发。
        (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .cancel(NOTIFICATION_ID)
        val cb = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == WidgetSnapshot.KEY_SNAPSHOT) sync(app, p)
        }
        listener = cb
        prefs.registerOnSharedPreferenceChangeListener(cb)
        // 进程重启时补一次：该续上的胶囊续上，该清掉的残留清掉。
        sync(app, prefs)
    }

    private fun ensureChannel(ctx: Context) {
        val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "充电进度",
                // Live Updates 硬性要求：渠道不能是 IMPORTANCE_MIN。
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "充电时显示实时进度（流体云 / 实时通知）"
                setShowBadge(false)
            },
        )
    }

    private fun sync(ctx: Context, prefs: SharedPreferences) {
        val raw = prefs.getString(WidgetSnapshot.KEY_SNAPSHOT, null)
        if (raw.isNullOrBlank()) return clear(ctx)
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return clear(ctx)

        val charging = o.optBoolean("isCharging", false)
        val updatedAt = o.optLong("updatedAt", 0L)
        val soc = o.optInt("soc", -1)
        val remain = o.optInt("chargeRemainMin", -1)
        val rangeKm = o.optInt("rangeKm", -1)
        // 实时功率来自 interval.charge.charge_rate（约 3 秒一帧），单位尚未实证，
        // 暂按 kW 展示；取整数避免每帧抖动导致通知频繁重发。
        val power = o.optDouble("chargeRateKw", Double.NaN).takeIf { it.isFinite() && it > 0 }?.let { it.toInt() }
        if (!charging || updatedAt <= 0L || System.currentTimeMillis() - updatedAt > FRESH_MS) {
            return clear(ctx)
        }

        val key = "$soc|$remain|$power|$rangeKm"
        if (key == lastKey) return

        val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 36 && !manager.canPostPromotedNotifications()) {
            // 用户在系统设置里关掉了本应用的「实时通知」：仍发普通持续通知，不强行拉设置页。
            Log.i(TAG, "promoted notifications disabled by user")
        }

        val pct = soc.coerceIn(0, 100)
        val title = buildString {
            append("正在充电")
            if (power != null) append(" · $power kW")
        }
        val text = buildString {
            append("$pct%")
            if (remain > 0) append(" · 约 $remain 分钟充满")
            if (rangeKm > 0) append(" · $rangeKm km")
        }

        val builder = Notification.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_charge_live)
            .setContentTitle(title)
            .setContentText(text)
            // Live Updates 硬性要求：ongoing + contentTitle + 无 RemoteViews +
            // 不 setColorized(true) + 非 groupSummary + 渠道非 IMPORTANCE_MIN。
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(openApp(ctx))

        if (Build.VERSION.SDK_INT >= 36) {
            // Android 16 进度轨道：按电量着色 + 轨道上的闪电追踪图标。
            // 注意 ProgressStyle 会覆盖 Builder.setProgress 的 extras，二者只取其一。
            builder.setStyle(
                Notification.ProgressStyle()
                    .setStyledByProgress(true)
                    .setProgress(pct)
                    .addProgressSegment(
                        Notification.ProgressStyle.Segment(100).setColor(Color.parseColor("#34C759")),
                    )
                    .setProgressTrackerIcon(
                        Icon.createWithResource(ctx, R.drawable.ic_charge_live),
                    ),
            )
            // 状态栏胶囊文字建议 ≤ 7 字符，如 "68% 32m"。
            val chip = "$pct%" + if (remain > 0) " ${remain}m" else ""
            builder.setShortCriticalText(chip)
            // compileSdk 36.0 上 setRequestPromotedOngoing 未必存在，走 extra 最稳。
            builder.extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
        } else {
            builder.setProgress(100, pct, false)
        }

        manager.notify(NOTIFICATION_ID, builder.build())
        lastKey = key
        Log.i(TAG, "posted $title | $text")
    }

    private fun clear(ctx: Context) {
        if (lastKey == null) return
        val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(NOTIFICATION_ID)
        lastKey = null
        Log.i(TAG, "cancelled")
    }

    private fun openApp(ctx: Context): PendingIntent {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }
}
