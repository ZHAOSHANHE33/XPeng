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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.modules.core.DeviceEventManagerModule
import com.facebook.react.bridge.Promise
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.icons.CouiIcons
import com.itos.coui.navigation.CouiNavigationBarAction
import com.itos.coui.navigation.CouiNavigationItem
import com.itos.coui.navigation.NavigationBar
import com.itos.coui.theme.CouiColorScheme
import com.itos.coui.theme.CouiTheme
import java.lang.ref.WeakReference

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
        private const val TAG = "coui"
        private const val VIEW_TAG = "coui_nav_overlay"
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

    /** COUI 渲染器是否可用；为 false 时只挂出一块空白，JS 应回退到自带底栏。 */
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
                // 只覆盖底部一条，不拦截 RN 正文的手势与滚动
                setContent { CouiFloatingBar() }
            }
            // 固定高度 112dp 并贴底：不能 WRAP_CONTENT，否则 COUI 的 fillMaxSize 背景源
            // 会撑满整屏把 RN 正文盖住，底栏也会跑到屏幕顶部。
            val heightPx = (112 * activity.resources.displayMetrics.density).toInt()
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
                val renderer = remember { runCatching { CouiFloatingRenderer() }.getOrNull() }
                contentReady = renderer != null
                if (renderer == null) {
                    XpengLog.log(TAG, "floating renderer unavailable, fallback to RN nav")
                }
                if (renderer != null) {
                    // 背景源是兄弟节点：NavigationBar 位于录制节点之外，采样近似页面底色。
                    // 只能用「向上淡出」的渐变，不能满铺实心底色——实心会把整条 112dp 盖成
                    // 米白块，把下面滚动的卡片（胎压等）硬生生遮住，看起来也不悬浮。
                    // 仅在渲染器可用时铺，避免挡住 RN 回退底栏。
                    Box(
                        Modifier
                            .fillMaxSize()
                            .couiBackdrop(backdrop)
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.45f to bg.copy(alpha = 0.28f),
                                    0.75f to bg.copy(alpha = 0.62f),
                                    1f to bg.copy(alpha = 0.92f),
                                ),
                            ),
                    )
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
                            contentDescription = "充电记录",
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
