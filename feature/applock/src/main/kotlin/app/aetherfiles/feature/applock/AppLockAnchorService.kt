package app.aetherfiles.feature.applock

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Reads nothing (no events, no window content, see app_lock_anchor.xml). Android keeps an accessibility service
 * switched on and starts it again after the phone closes the app or restarts, and starting it brings App Lock back.
 * A force-stop still switches it off, as it does for every accessibility service.
 */
@AndroidEntryPoint
class AppLockAnchorService : AccessibilityService() {
    @Inject
    lateinit var store: AppLockStore

    override fun onServiceConnected() {
        super.onServiceConnected()
        AppLockService.sync(this, store)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit
}