package com.prirai.android.nira.browser.tabs

import android.os.Handler
import android.os.Looper
import mozilla.components.browser.state.action.BrowserAction
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.selector.findTab
import mozilla.components.browser.state.state.BrowserState
import mozilla.components.lib.state.Middleware
import mozilla.components.lib.state.MiddlewareContext

/**
 * The start page (about:homepage, the profile page) is pinned: anything the user opens from it
 * (address bar, search, bookmark, link) opens in a NEW tab and the start page stays where it is.
 * Applies to normal tabs of every profile, including the default one; private tabs are untouched.
 */
class StartPageLockMiddleware(
    private val openInNewTab: (url: String, contextId: String?) -> Unit,
) : Middleware<BrowserState, BrowserAction> {

    override fun invoke(
        context: MiddlewareContext<BrowserState, BrowserAction>,
        next: (BrowserAction) -> Unit,
        action: BrowserAction,
    ) {
        if (action is EngineAction.LoadUrlAction) {
            val tab = context.state.findTab(action.tabId)
            if (tab != null && !tab.content.private && tab.content.url == START_URL && action.url != START_URL) {
                val target = action.url
                val contextId = tab.contextId
                // do the work outside of the store's dispatch
                Handler(Looper.getMainLooper()).post { openInNewTab(target, contextId) }
                return
            }
        }
        next(action)
    }

    companion object {
        const val START_URL = "about:homepage"
    }
}
