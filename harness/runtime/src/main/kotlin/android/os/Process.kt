package android.os

/** The JVM has no per-thread niceness to set, so priorities are accepted and ignored. */
object Process {
    const val THREAD_PRIORITY_DEFAULT = 0
    const val THREAD_PRIORITY_BACKGROUND = 10
    const val THREAD_PRIORITY_LOWEST = 19
    const val THREAD_PRIORITY_FOREGROUND = -2
    const val THREAD_PRIORITY_DISPLAY = -4

    @JvmStatic fun myPid(): Int = ProcessHandle.current().pid().toInt()
    @JvmStatic fun myTid(): Int = Thread.currentThread().threadId().toInt()
    @JvmStatic fun myUid(): Int = 10_000
    /** SystemClock.elapsedRealtime() when the process started: that shim's own zero point. */
    @JvmStatic fun getStartElapsedRealtime(): Long = 1_000_000
    @JvmStatic fun getStartUptimeMillis(): Long = 1_000_000
    @JvmStatic fun setThreadPriority(priority: Int) = Unit
    @JvmStatic fun setThreadPriority(tid: Int, priority: Int) = Unit
}
