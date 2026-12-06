package com.focusguard.app.enforce

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * 在**没有 Activity** 的悬浮窗里承载 Compose 内容。
 *
 * Compose 需要 Lifecycle / SavedStateRegistry / ViewModelStore 三个 owner，
 * 悬浮窗只有 Service/Application 上下文，所以这里提供一个最小宿主。
 * （与 [AppBlockOverlay] 内部那套是同一思路，抽出来给草稿纸复用。）
 *
 * 这样悬浮窗里的草稿纸可以直接用 Compose 版 [com.focusguard.app.ui.components.ScratchpadOverlay]，
 * 不必再维护一份原生 View 实现 —— 之前两份实现分叉，正是
 * 「悬浮窗里草稿纸不能用/和答题页不一样」的根源。
 */
/**
 * 把三件套 owner 挂到**窗口根 View** 上。
 *
 * 关键：Compose 在 `AbstractComposeView.onAttachedToWindow` 里会去
 * **窗口根视图**（windowRootView）找 ViewTreeLifecycleOwner，而不是从
 * ComposeView 自己往上找。我们之前只挂在 ComposeView 上，所以
 * 悬浮窗里一挂载就抛 `ILlegalStateException: ViewTreeLifecycleOwner not found`。
 * AppBlockOverlay 能跑通，是因为它的 ComposeView 本身就是窗口根。
 */
internal fun attachOverlayOwners(root: android.view.View): OverlayComposeOwner {
    val owner = OverlayComposeOwner().apply { start() }
    root.setViewTreeLifecycleOwner(owner)
    root.setViewTreeSavedStateRegistryOwner(owner)
    root.setViewTreeViewModelStoreOwner(owner)
    return owner
}

fun overlayComposeView(context: Context, content: @Composable () -> Unit): ComposeView {
    val owner = OverlayComposeOwner().apply { start() }
    return ComposeView(context).apply {
        setViewTreeLifecycleOwner(owner)
        setViewTreeSavedStateRegistryOwner(owner)
        setViewTreeViewModelStoreOwner(owner)
        // 记住宿主，销毁时要把 Lifecycle 置 DESTROYED 并清 ViewModelStore，
        // 否则悬浮窗反复开关会累积泄漏
        tag = owner
        setContent(content)
    }
}

/**
 * 销毁悬浮窗里的 Compose 宿主。
 *
 * 只 removeView 不够：Lifecycle 还停在 RESUMED、ViewModelStore 里也还挂着东西。
 * 每次关闭/旋转重建都必须调用一次。
 */
fun destroyOverlayCompose(view: ComposeView) {
    runCatching {
        (view.tag as? OverlayComposeOwner)?.destroy()
    }
}

/**
 * 悬浮窗锁机页顶部的模式徽章（无障碍守护 / 普通模式守护）。
 * 文案与 View 版的 guardModeLabel() 保持一致。
 */
@Composable
fun LockModeBadge(text: String) {
    val accent = androidx.compose.material3.MaterialTheme.colorScheme.primary
    androidx.compose.foundation.layout.Box(
        modifier = androidx.compose.ui.Modifier
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
            .background(accent.copy(alpha = 0.14f))
            .border(1.dp, accent.copy(alpha = 0.40f), androidx.compose.foundation.shape.RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center
    ) {
        androidx.compose.material3.Text(
            text = text,
            fontSize = 12.sp,
            color = accent
        )
    }
}

internal class OverlayComposeOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    fun start() {
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        runCatching { lifecycleRegistry.currentState = Lifecycle.State.DESTROYED }
        runCatching { viewModelStore.clear() }
    }
}
