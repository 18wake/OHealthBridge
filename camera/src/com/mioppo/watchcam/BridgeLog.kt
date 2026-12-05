package com.mioppo.watchcam

import android.util.Log
import io.github.libxposed.api.XposedModule

object BridgeLog {
    /** 高频帧级日志开关（每帧/每 60 帧）。排查问题时置 true。 */
    private const val VERBOSE = false

    @Volatile
    var module: XposedModule? = null

    /** 高频日志：默认关闭，仅 VERBOSE 时输出。 */
    fun d(tag: String, msg: String) {
        if (!VERBOSE) return
        val m = module
        if (m != null) {
            m.log(Log.DEBUG, tag, msg)
        } else {
            Log.d(tag, msg)
        }
    }

    /**
     * 低频但关键的诊断日志（注册成功/失败、agentId 捕获、SDP 覆盖等）。
     *
     * 这类日志必须始终可见：一旦相机能力注册静默失败，表现就是“手表拍照助手没有预览、
     * 且再也看不到连接日志”，而从日志上完全看不出原因。用 DEBUG 级别避免刷屏，
     * 但不受 VERBOSE 限制。
     */
    fun diag(tag: String, msg: String) {
        val m = module
        if (m != null) {
            m.log(Log.DEBUG, tag, msg)
        } else {
            Log.d(tag, msg)
        }
    }

    fun i(tag: String, msg: String) {
        val m = module
        if (m != null) {
            m.log(Log.INFO, tag, msg)
        } else {
            Log.i(tag, msg)
        }
    }

    fun e(tag: String, msg: String, tr: Throwable? = null) {
        val m = module
        if (m != null) {
            if (tr != null) m.log(Log.ERROR, tag, msg, tr) else m.log(Log.ERROR, tag, msg)
        } else {
            if (tr != null) Log.e(tag, msg, tr) else Log.e(tag, msg)
        }
    }
}
