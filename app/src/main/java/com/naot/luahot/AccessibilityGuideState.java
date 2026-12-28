package com.naot.luahot;

/**
 * Shared state between MainActivity's accessibility guide and the accessibility
 * service. Kept static so the service can bring the app back after the user
 * enables it in system settings.
 */
final class AccessibilityGuideState {

    private AccessibilityGuideState() {
    }

    /** True after the guide opened settings and the user has not returned yet. */
    static volatile boolean pendingReturnToApp;

    /** True while MainActivity is resumed. */
    static volatile boolean appForeground;
}
