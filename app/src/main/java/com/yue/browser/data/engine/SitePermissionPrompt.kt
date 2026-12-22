package com.yue.browser.data.engine

/** Resource a website is requesting through the browser. */
enum class SitePermissionKind {
    LOCATION,
    CAMERA,
    MICROPHONE
}

/** Decision returned by the themed Compose site-permission modal. */
enum class SitePermissionDecision {
    ALLOW,
    BLOCK,
    CANCEL
}

/**
 * One pending site-permission prompt (camera/microphone/location), emitted by
 * the WebView clients and rendered as a themed Compose modal by the UI layer.
 * The action lambdas are owned by the WebView client (they capture the WebView
 * callbacks and settings) and are invoked on the main thread when the user
 * chooses.
 */
data class SitePermissionPromptRequest(
    val tabId: String,
    val host: String,
    val origin: String,
    val permissions: List<SitePermissionKind>,
    val onAllow: () -> Unit,
    val onBlock: () -> Unit,
    val onCancel: () -> Unit
)
