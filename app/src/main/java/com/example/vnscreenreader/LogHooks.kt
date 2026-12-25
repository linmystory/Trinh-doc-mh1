package com.example.vnscreenreader

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.example.vnscreenreader.core.Diag

/** Ghi vòng đời các màn hình (Activity) vào nhật ký hoạt động: chỉ tên lớp, không có tiêu đề, tham số hay nội dung. */
class ScreenLifecycleLogger : Application.ActivityLifecycleCallbacks {
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) =
        note(activity, if (savedInstanceState == null) "created" else "recreated")

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityResumed(activity: Activity) = note(activity, "resumed")

    override fun onActivityPaused(activity: Activity) = note(activity, "paused")

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = note(activity, if (activity.isFinishing) "finished" else "destroyed")

    private fun note(activity: Activity, event: String) = Diag.log("ACTIVITY") { "${activity.javaClass.simpleName} $event" }
}
