package com.logiconsole.xpcarinfo.bridge

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.modules.core.DeviceEventManagerModule
import com.itos.coui.icons.CouiIcons
import java.lang.ref.WeakReference

/**
 * 原生 Compose 悬浮底栏。
 *
 * RN 页面继续由 Fabric 渲染，本模块只在窗口底部挂一条 ComposeView，
 * 自己画悬浮胶囊（车控 / 状态 / 设置 三页切换 + 左右圆形按钮），
 * 并通过 DeviceEventEmitter 与 JS 双向同步选中态、深浅色和键盘显隐。
 *
 * 注意：这里刻意不用 COUI-Kit 的 `NavigationBar` / `couiBackdrop`：
 * COUI 的模糊材质必须采样 Compose 树内的背景源，而 RN 页面根本不在
 * Compose 树里，只能用「假背景」近似：铺实心色会变成盖住内容的米白块，
 * 铺透明/渐变又会被采样成黑色带（材质把空采样当黑底合成）。
 * 所以这里用纯 Compose 基础组件画半透明悬浮胶囊，完全受控。
 */
class CouiNavModule(private val ctx: ReactApplicationContext) :
    ReactContextBaseJavaModule(ctx) {

    companion object {
        private const val TAG = "coui"
        private const val VIEW_TAG = "coui_nav_overlay"

        /** 底栏总高：胶囊 62dp + 底部间距 + 系统手势条由 Compose 内部自行避让。 */
        private const val OVERLAY_HEIGHT_DP = 112
        private var instance: CouiNavModule? = null
        private var pendingActivity: WeakReference<Activity>? = null

        /**
         * 由 MainActivity.onCreate / onResume 调用，把悬浮栏挂到当前窗口。
         *
         * RN 原生模块要等 ReactContext 创建后才实例化，通常晚于 onCreate：
         * 这时 instance 还是 null，之前直接静默丢掉了 attach，底栏也就从未出现。
         * 先把 Activity 记下来，模块 init 时补挂，onResume 再补一次保险。
         */
        @JvmStatic
        fun attach(activity: Activity) {
            pendingActivity = WeakReference(activity)
            instance?.attachInternal(activity)
        }
    }

    private var selectedIndex by mutableIntStateOf(0)
    private var darkMode by mutableStateOf(false)
    private var barVisible by mutableStateOf(true)
    private var composedView: ComposeView? = null

    /** 底栏内容是否已正常合成；为 false 时 JS 应回退到自带底栏。 */
    private var contentReady = false
    private val main = Handler(Looper.getMainLooper())

    init {
        instance = this
        // 模块晚于 Activity 创建：把之前挂起的 Activity 补挂一次。
        pendingActivity?.get()?.let { attachInternal(it) }
    }

    override fun getName(): String = "CouiNav"

    private fun attachInternal(activity: Activity) {
        main.post {
            if (Build.VERSION.SDK_INT < 34) {
                XpengLog.log(TAG, "skip attach: sdk=${Build.VERSION.SDK_INT}")
                return@post
            }
            if (activity.isFinishing || activity.isDestroyed) return@post
            val decor = activity.window?.decorView as? ViewGroup ?: return@post
            if (composedView?.parent === decor) {
                emit("coui:attached", Arguments.createMap())
                return@post
            }
            // 去重：Activity 重建或模块实例更换时，decor 上可能残留同 tag 的旧覆盖层。
            for (i in 0 until decor.childCount) {
                if (decor.getChildAt(i).tag == VIEW_TAG) {
                    runCatching { decor.removeViewAt(i) }
                    break
                }
            }
            val view = ComposeView(activity).apply {
                tag = VIEW_TAG
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                // 只覆盖底部一条，不拦截 RN 正文的手势与滚动
                setContent { CouiFloatingBar() }
            }
            val heightPx = (OVERLAY_HEIGHT_DP * activity.resources.displayMetrics.density).toInt()
            runCatching {
                decor.addView(
                    view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        heightPx,
                        Gravity.BOTTOM,
                    ),
                )
            }.onSuccess {
                composedView = view
                XpengLog.log(
                    TAG,
                    "attached h=$heightPx decorChildren=${decor.childCount} sdk=${Build.VERSION.SDK_INT}",
                )
                emit("coui:attached", Arguments.createMap())
            }.onFailure {
                XpengLog.log(TAG, "attach failed: ${it.javaClass.simpleName}: ${it.message}")
            }
        }
    }

    /** JS 侧用来判断原生胶囊是否真的挂上了；没挂上则回退到 RN 自己的 BottomNav。 */
    @ReactMethod
    fun isAttached(promise: Promise) {
        main.post {
            val v = composedView
            promise.resolve(v != null && v.parent != null && v.isAttachedToWindow && contentReady)
        }
    }

    @ReactMethod
    fun setSelectedTab(index: Int) {
        val clamped = index.coerceIn(0, 2)
        main.post { if (selectedIndex != clamped) selectedIndex = clamped }
    }

    @ReactMethod
    fun setDarkTheme(dark: Boolean) {
        main.post { darkMode = dark }
    }

    @ReactMethod
    fun setVisible(visible: Boolean) {
        main.post { barVisible = visible }
    }

    private fun emit(name: String, value: Any) {
        if (!ctx.hasActiveReactInstance()) return
        ctx.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java).emit(name, value)
    }

    private fun select(index: Int) {
        if (selectedIndex == index) return
        selectedIndex = index
        emit("coui:tab-selected", Arguments.createMap().apply { putInt("index", index) })
    }

    @Composable
    private fun CouiFloatingBar() {
        contentReady = true
        // lumaga 暖金调色
        val ink = if (darkMode) Color(0xFFF5EFE8) else Color(0xFF2A2622)
        val muted = if (darkMode) Color(0xFF9A9187) else Color(0xFF8A8177)
        val accent = if (darkMode) Color(0xFFE4BD88) else Color(0xFF9A7144)
        val capsuleBg = if (darkMode) Color(0xE62C2925) else Color(0xF2FFFDFA)
        val selectedBg = if (darkMode) Color(0x2EE4BD88) else Color(0x33C09D73)
        val edge = if (darkMode) Color(0x33E4BD88) else Color(0x40B49B7D)

        val tabs = listOf(
            "车控" to CouiIcons.Filled.GridSliders,
            "状态" to CouiIcons.Filled.Battery,
            "设置" to CouiIcons.Filled.SettingDetail,
        )
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

        Box(
            Modifier
                .fillMaxWidth()
                .height(OVERLAY_HEIGHT_DP.dp)
                .padding(
                    start = 14.dp,
                    end = 14.dp,
                    bottom = navBottom + 8.dp,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            if (!barVisible) return@Box
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                CircleAction(
                    icon = CouiIcons.Filled.DarkLight,
                    description = "切换深浅色",
                    bg = capsuleBg,
                    tint = ink,
                    edge = edge,
                ) { emit("coui:toggle-theme", Arguments.createMap()) }

                // 中间悬浮胶囊，占满两侧圆按钮之间的宽度
                Row(
                    Modifier
                        .weight(1f)
                        .height(62.dp)
                        .shadow(10.dp, RoundedCornerShape(31.dp))
                        .background(capsuleBg, RoundedCornerShape(31.dp))
                        .border(1.dp, edge, RoundedCornerShape(31.dp))
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEachIndexed { index, (label, icon) ->
                        val selected = selectedIndex == index
                        val tint = if (selected) accent else muted
                        Box(
                            Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .then(
                                    if (selected) {
                                        Modifier.background(selectedBg, RoundedCornerShape(24.dp))
                                    } else {
                                        Modifier
                                    },
                                )
                                .clickable { select(index) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Image(
                                    imageVector = icon,
                                    contentDescription = label,
                                    colorFilter = ColorFilter.tint(tint),
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.height(2.dp))
                                BasicText(
                                    text = label,
                                    style = TextStyle(
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = tint,
                                    ),
                                )
                            }
                        }
                    }
                }

                CircleAction(
                    icon = CouiIcons.Filled.Radar,
                    description = "充电记录",
                    bg = capsuleBg,
                    tint = ink,
                    edge = edge,
                ) { emit("coui:refresh", Arguments.createMap()) }
            }
        }
    }

    @Composable
    private fun CircleAction(
        icon: ImageVector,
        description: String,
        bg: Color,
        tint: Color,
        edge: Color,
        onClick: () -> Unit,
    ) {
        Box(
            Modifier
                .size(48.dp)
                .shadow(8.dp, CircleShape)
                .background(bg, CircleShape)
                .border(1.dp, edge, CircleShape)
                .clip(CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                imageVector = icon,
                contentDescription = description,
                colorFilter = ColorFilter.tint(tint),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
