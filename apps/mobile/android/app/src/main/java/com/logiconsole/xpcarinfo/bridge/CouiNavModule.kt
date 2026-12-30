package com.logiconsole.xpcarinfo.bridge

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.modules.core.DeviceEventManagerModule
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.icons.CouiIcons
import com.itos.coui.navigation.CouiNavigationBarAction
import com.itos.coui.navigation.CouiNavigationItem
import com.itos.coui.navigation.NavigationBar
import com.itos.coui.theme.CouiColorScheme
import com.itos.coui.theme.CouiTheme

/**
 * 原生 COUI 悬浮底栏（COUI-Kit 17.0.2，与 LumaGA-Coui 同源）。
 *
 * RN 页面继续由 Fabric 渲染，本模块只在窗口底部挂一条很窄的 ComposeView，
 * 用真正的 `NavigationBar` 胶囊承载 车控 / 状态 / 设置 三页切换，
 * 并通过 DeviceEventEmitter 与 JS 双向同步选中态、深浅色和键盘显隐。
 */
class CouiNavModule(private val ctx: ReactApplicationContext) :
    ReactContextBaseJavaModule(ctx) {

    companion object {
        private const val TAG = "CouiNav"
        private var instance: CouiNavModule? = null

        /** 由 MainActivity.onCreate 调用， attaches 悬浮栏到当前窗口。 */
        @JvmStatic
        fun attach(activity: Activity) {
            instance?.attachInternal(activity)
        }
    }

    private var selectedIndex by mutableIntStateOf(0)
    private var darkMode by mutableStateOf(false)
    private var barVisible by mutableStateOf(true)
    private var composedView: ComposeView? = null

    init {
        instance = this
    }

    override fun getName(): String = "CouiNav"

    private fun attachInternal(activity: Activity) {
        if (Build.VERSION.SDK_INT < 34) return
        val decor = activity.window.decorView as? ViewGroup ?: return
        if (composedView?.parent === decor) return
        composedView?.let { runCatching { decor.removeView(it) } }
        val view = ComposeView(activity).apply {
            // 只覆盖底部一条，不拦截 RN 正文的手势与滚动
            setContent { CouiFloatingBar() }
        }
        composedView = view
        // 固定高度 112dp 并贴底：不能 WRAP_CONTENT，否则 COUI 的 fillMaxSize 背景源
        // 会撑满整屏把 RN 正文盖住，底栏也会跑到屏幕顶部。
        val heightPx = (112 * activity.resources.displayMetrics.density).toInt()
        decor.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                heightPx,
                Gravity.BOTTOM,
            ),
        )
    }

    private val main = Handler(Looper.getMainLooper())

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
        selectedIndex = index
        emit("coui:tab-selected", Arguments.createMap().apply { putInt("index", index) })
    }

    @Composable
    private fun CouiFloatingBar() {
        CouiTheme(darkTheme = darkMode, colorScheme = couiColors(darkMode)) {
            val backdrop = rememberCouiBackdrop()
            val bg = if (darkMode) Color(0xFF100F0D) else Color(0xFFF6F0EA)
            val items = listOf(
                CouiNavigationItem("车控", CouiIcons.Filled.GridSliders),
                CouiNavigationItem("状态", CouiIcons.Filled.Battery),
                CouiNavigationItem("设置", CouiIcons.Filled.SettingDetail),
            )
            Box(Modifier.fillMaxWidth().height(112.dp)) {
                // 背景源是兄弟节点：NavigationBar 位于录制节点之外，采样近似页面底色。
                Box(Modifier.fillMaxSize().couiBackdrop(backdrop).background(bg))
                val renderer = remember { runCatching { CouiFloatingRenderer() }.getOrNull() }
                if (renderer != null) {
                    NavigationBar(
                        modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
                        backdrop = backdrop,
                        renderer = renderer,
                        items = items,
                        selectedIndex = selectedIndex,
                        visible = barVisible,
                        showSelectionIndicator = true,
                        leftAction = CouiNavigationBarAction(
                            icon = CouiIcons.Filled.DarkLight,
                            contentDescription = "切换深浅色",
                            onClick = { emit("coui:toggle-theme", Arguments.createMap()) },
                        ),
                        rightAction = CouiNavigationBarAction(
                            icon = CouiIcons.Filled.Radar,
                            contentDescription = "刷新车况",
                            onClick = { emit("coui:refresh", Arguments.createMap()) },
                        ),
                        onSelection = { select(it) },
                    )
                }
            }
        }
    }
}

/** lumaga 暖金 COUI 色板：明色米白 + 暖金，暗色深棕灰 + 浅金。 */
private fun couiColors(dark: Boolean) = if (dark) {
    CouiColorScheme(
        accent = Color(0xFFE4BD88),
        onAccent = Color(0xFF1A1612),
        surface = Color(0xFF100F0D),
        container = Color(0xFF1C1A17),
        onSurface = Color(0xFFF5EFE8),
        onSurfaceVariant = Color(0xFF9A9187),
        outlineVariant = Color(0x33FFFFFF),
        background = Color(0xFF100F0D),
        card = Color(0x1AFFFFFF),
        barMaterialBase = Color(0xFF2A231C),
    )
} else {
    CouiColorScheme(
        accent = Color(0xFFC09D73),
        onAccent = Color.White,
        surface = Color(0xFFF6F0EA),
        container = Color(0xFFFFFDF9),
        onSurface = Color(0xFF2A2622),
        onSurfaceVariant = Color(0xFF8A8177),
        outlineVariant = Color(0x1F000000),
        background = Color(0xFFF6F0EA),
        card = Color(0xFFFFFDF9),
        barMaterialBase = Color(0xFFE9D6BE),
    )
}
