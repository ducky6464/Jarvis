package com.jarvis.assistant

/** Tracks whether one of JARVIS's activities is currently visible to the user. */
internal object JarvisAppVisibility {
    @Volatile private var visibleActivities = 0

    @Synchronized
    fun activityStarted() {
        visibleActivities += 1
    }

    @Synchronized
    fun activityStopped() {
        visibleActivities = (visibleActivities - 1).coerceAtLeast(0)
    }

    fun isVisible(): Boolean = visibleActivities > 0
}
