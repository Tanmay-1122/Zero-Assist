/* Copyright 2026 Zero-Assist Community. MIT License. */
package com.zeroclaw.android.service

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.io.Closeable

/** One short-lived window. Its dim scrim and bottom panel match the Android Assist host. */
internal class VoiceOverlayWindow(
    context: Context,
    private val onFocus: (Boolean) -> Unit,
    private val onDismiss: () -> Unit,
    private val onHidden: () -> Unit,
) : SavedStateRegistryOwner, ViewModelStoreOwner, Closeable {
    private val state = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = state.savedStateRegistry
    override val lifecycle = LifecycleRegistry(this)
    override val viewModelStore = ViewModelStore()
    private val windowContext = context.overlayContext()
    private val manager = checkNotNull(windowContext.getSystemService(WindowManager::class.java))
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var unregisterBack: (() -> Unit)? = null
    var focused = false
        private set

    private val root = object : FrameLayout(windowContext) {
        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            updateFocus()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            updateFocus()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            updateFocus()
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onDismiss()
            return true
        }
    }
    private val compose = ComposeView(windowContext)

    init {
        state.performAttach()
        state.performRestore(null)
        lifecycle.currentState = Lifecycle.State.STARTED
        root.setViewTreeLifecycleOwner(this)
        root.setViewTreeViewModelStoreOwner(this)
        root.setViewTreeSavedStateRegistryOwner(this)
        root.filterTouchesWhenObscured = true
        root.addView(compose, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    }

    fun show(content: @Composable () -> Unit) {
        compose.setContent(content)
        manager.addView(root, voiceOverlayParams())
        if (Build.VERSION.SDK_INT >= 33) registerBack()
    }

    @RequiresApi(33)
    private fun registerBack() {
        val dispatcher = root.findOnBackInvokedDispatcher() ?: return
        val callback = OnBackInvokedCallback { onDismiss() }
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        unregisterBack = { dispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    private fun updateFocus() {
        if (closed) return
        val active = root.isShown && root.hasWindowFocus() && root.windowVisibility == FrameLayout.VISIBLE &&
            root.width > 0 && root.height > 0
        if (active == focused) return
        focused = active
        onFocus(active)
        lifecycle.currentState = if (active) Lifecycle.State.RESUMED else Lifecycle.State.STARTED
        if (!active) {
            // Do not remove a view in the middle of a WindowManager traversal.
            main.post { if (!closed && !focused) onHidden() }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        focused = false
        onFocus(false)
        unregisterBack?.invoke()
        lifecycle.currentState = Lifecycle.State.DESTROYED
        compose.disposeComposition()
        runCatching { manager.removeViewImmediate(root) }
        viewModelStore.clear()
    }
}

@Suppress("DEPRECATION")
internal fun voiceOverlayParams() = LayoutParams(
    LayoutParams.MATCH_PARENT,
    LayoutParams.MATCH_PARENT,
    LayoutParams.TYPE_APPLICATION_OVERLAY,
    LayoutParams.FLAG_SECURE or LayoutParams.FLAG_HARDWARE_ACCELERATED,
    PixelFormat.TRANSLUCENT,
).apply {
    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
    softInputMode = LayoutParams.SOFT_INPUT_ADJUST_RESIZE or LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    } else {
        flags = flags or LayoutParams.FLAG_LAYOUT_IN_SCREEN
    }
    title = "Zero-Assist voice assistant"
}

private fun Context.overlayContext(): Context {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return this
    val display = checkNotNull(getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY))
    return createDisplayContext(display).createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
}
