package com.kilombino.kilowallet.app

import androidx.compose.ui.window.ComposeUIViewController
import com.kilombino.kilowallet.app.ui.App
import platform.UIKit.UIViewController

/**
 * Entry point for Swift: `MainViewControllerKt.MainViewController(bridge:demo:lab:)`. [demo] and
 * [lab] come only from Debug builds (screenshot runs; Swift passes nil in Release).
 */
fun MainViewController(bridge: IosBridge, demo: String?, lab: String?): UIViewController {
    val platform = IosPlatform(bridge, demo?.takeIf { it.isNotBlank() }, lab?.takeIf { demo != null && it.isNotBlank() })
    return ComposeUIViewController { App(platform) }
}
