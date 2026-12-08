package com.mioppo.watchcam.bridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.Surface
import com.mioppo.watchcam.BridgeLog
import com.xiaomi.camera.rcs.IRemoteControl
import com.xiaomi.camera.rcs.IRemoteControlClient

/**
 * Binds to Xiaomi Camera's RemoteControlService (com.xiaomi.camera.REMOTE_CONTROL_SERVICE_BIND)
 * using target_ability_level = 3 (Direct Surface mode) so Xiaomi Camera's StreamingSurfaceRenderThread
 * renders live preview frames directly into our MediaCodec input Surface.
 */
class XiaomiCameraRcsClient(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onCameraReady()
        fun onCameraDisconnected()
        fun onZoomRatioChanged(zoomRatio: Float)
        fun onCameraFacingChanged(facing: Int)
        fun onCapturingModeChanged(mode: Int)
        fun onRecordingStateChanged(state: Int)
    }

    companion object {
        private const val TAG = "MiOppoBridge-RCS"
        const val ACTION_BIND = "com.xiaomi.camera.REMOTE_CONTROL_SERVICE_BIND"
        const val PACKAGE_MI_CAMERA = "com.android.camera"
        const val ABILITY_LEVEL_DIRECT_SURFACE = 3

        const val KEY_TARGET_ABILITY_LEVEL = "target_ability_level"
        const val KEY_START_CAMERA_ACTIVITY = "start_camera_activity"
        const val KEY_CAMERA_FACING = "camera_facing"
        const val KEY_LAUNCH_SOURCE = "camera_launch_source"

        const val KEY_CODEC_SURFACE = "codec_surface"
        const val KEY_VIDEO_RES_X = "video_res_x"
        const val KEY_VIDEO_RES_Y = "video_res_y"
        const val KEY_VIDEO_FPS = "video_frame_rate"

        const val REQ_ZOOM_IN = "com.xiaomi.camera.rcs.zoomIn"
        const val REQ_ZOOM_OUT = "com.xiaomi.camera.rcs.zoomOut"
        const val REQ_SET_TIMER = "com.xiaomi.camera.rcs.setTimerDuration"

        const val CB_ZOOM_CHANGED = "com.xiaomi.wearable.onZoomRatioChanged"
        const val CB_FACING_CHANGED = "com.xiaomi.wearable.onCameraFacingChanged"
        const val CB_MODE_CHANGED = "com.xiaomi.wearable.onCapturingModeChanged"
        const val CB_RECORDING_CHANGED = "com.xiaomi.wearable.onRecordingStateChanged"
        const val CB_GROUP_OWNER_DIED = "com.xiaomi.wearable.onGroupOwnerDied"

        private const val FALLBACK_START_DELAY_MS = 350L
        private const val COLD_START_WINDOW_MS = 4500L
        private const val COLD_START_DISCONNECT_GRACE_MS = 1500L
        private const val STEADY_DISCONNECT_GRACE_MS = 500L
        private const val COLD_START_RETRY_DELAY_MS = 300L
        private const val FRAME_RECOVERY_MIN_DELAY_MS = 150L
        private const val MAX_COLD_START_RETRIES = 2
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var service: IRemoteControl? = null

    @Volatile
    private var bound = false

    @Volatile
    private var streaming = false

    private var pendingSurface: Surface? = null
    private var pendingWidth: Int = 360
    private var pendingHeight: Int = 360
    private var pendingFps: Int = 20

    @Volatile
    private var connectStartMs: Long = 0L

    @Volatile
    private var pendingDisconnect: Boolean = false

    @Volatile
    private var lastState3Ms: Long = 0L

    @Volatile
    private var coldStartRetryCount: Int = 0

    @Volatile
    private var stopped: Boolean = false

    private val fallbackStartRunnable = Runnable {
        if (!stopped && !streaming && service != null) {
            maybeStartStreaming(force = false)
        }
    }

    private val coldStartRetryRunnable = Runnable {
        if (!stopped && pendingDisconnect && service != null) {
            BridgeLog.diag(TAG, "Cold-start retry startStreaming (#$coldStartRetryCount)")
            maybeStartStreaming(force = true)
        }
    }

    private val disconnectRunnable = Runnable {
        if (!stopped && pendingDisconnect) {
            pendingDisconnect = false
            BridgeLog.diag(TAG, "Confirmed camera disconnect after grace period")
            listener.onCameraDisconnected()
        }
    }

    private val clientStub = object : IRemoteControlClient.Stub() {
        override fun onStreamingServerStateChanged(state: Int, extras: Bundle?) {
            BridgeLog.diag(TAG, "onStreamingServerStateChanged state=$state")
            if (stopped) return
            when (state) {
                2 -> {
                    mainHandler.removeCallbacks(fallbackStartRunnable)
                    mainHandler.removeCallbacks(coldStartRetryRunnable)
                    mainHandler.removeCallbacks(disconnectRunnable)
                    pendingDisconnect = false
                    listener.onCameraReady()
                    // Camera activity is now ready/resumed: always (re)send startStreaming with codec_surface
                    maybeStartStreaming(force = true)
                }
                // state=3 (streaming stopped) can fire transiently during Xiaomi Camera cold start
                // (surface/capture session handoff) before the real preview stabilizes.
                // Debounce it inside a grace window instead of immediately tearing down the session.
                3 -> {
                    streaming = false
                    val now = SystemClock.uptimeMillis()
                    lastState3Ms = now
                    pendingDisconnect = true
                    mainHandler.removeCallbacks(disconnectRunnable)
                    val inColdStartWindow = (now - connectStartMs) in 0L..COLD_START_WINDOW_MS
                    val graceMs = if (inColdStartWindow) {
                        COLD_START_DISCONNECT_GRACE_MS
                    } else {
                        STEADY_DISCONNECT_GRACE_MS
                    }
                    mainHandler.postDelayed(disconnectRunnable, graceMs)
                    if (inColdStartWindow && coldStartRetryCount < MAX_COLD_START_RETRIES) {
                        coldStartRetryCount++
                        mainHandler.removeCallbacks(coldStartRetryRunnable)
                        mainHandler.postDelayed(coldStartRetryRunnable, COLD_START_RETRY_DELAY_MS)
                    }
                }
                0 -> streaming = false
            }
        }

        override fun onStreamingSessionStateChanged(state: Int, extras: Bundle?) {
            BridgeLog.d(TAG, "onStreamingSessionStateChanged state=$state")
        }

        override fun customCallback(extensionName: String?, payload: Bundle?) {
            if (extensionName == null || payload == null) return
            when (extensionName) {
                CB_ZOOM_CHANGED -> listener.onZoomRatioChanged(payload.getFloat("zoom_ratio", 1.0f))
                CB_FACING_CHANGED -> listener.onCameraFacingChanged(payload.getInt("camera_facing", 0))
                CB_MODE_CHANGED -> {
                    val mode = payload.getInt("capturing_mode", payload.getInt("curr_mode", 163))
                    BridgeLog.d(TAG, "onCapturingModeChanged mode=$mode")
                    listener.onCapturingModeChanged(mode)
                }
                CB_RECORDING_CHANGED -> {
                    val state = payload.getInt("com.xiaomi.camera.rcs.recordingState", 0)
                    BridgeLog.d(TAG, "onRecordingStateChanged state=$state")
                    listener.onRecordingStateChanged(state)
                }
                CB_GROUP_OWNER_DIED -> {
                    pendingDisconnect = false
                    mainHandler.removeCallbacksAndMessages(null)
                    if (!stopped) listener.onCameraDisconnected()
                }
            }
        }

        override fun getCustomOptions(): Bundle {
            return Bundle().apply {
                putInt(KEY_TARGET_ABILITY_LEVEL, ABILITY_LEVEL_DIRECT_SURFACE)
                putBoolean(KEY_START_CAMERA_ACTIVITY, true)
                putInt(KEY_CAMERA_FACING, -1)
                putString(KEY_LAUNCH_SOURCE, "miwatch")
            }
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (stopped) return
            BridgeLog.d(TAG, "Connected to Xiaomi RemoteControlService")
            val rcs = IRemoteControl.Stub.asInterface(binder)
            service = rcs
            try {
                val ret = rcs.register(clientStub)
                BridgeLog.diag(TAG, "register() returned $ret")
                mainHandler.removeCallbacks(fallbackStartRunnable)
                mainHandler.postDelayed(fallbackStartRunnable, FALLBACK_START_DELAY_MS)
            } catch (t: Throwable) {
                BridgeLog.e(TAG, "register() failed: ${t.message}", t)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            BridgeLog.d(TAG, "Disconnected from Xiaomi RemoteControlService")
            pendingDisconnect = false
            mainHandler.removeCallbacksAndMessages(null)
            service = null
            streaming = false
            if (!stopped) listener.onCameraDisconnected()
        }
    }

    fun onFrameProduced() {
        if (!stopped && pendingDisconnect && SystemClock.uptimeMillis() - lastState3Ms >= FRAME_RECOVERY_MIN_DELAY_MS) {
            pendingDisconnect = false
            streaming = true
            mainHandler.removeCallbacks(disconnectRunnable)
            mainHandler.removeCallbacks(coldStartRetryRunnable)
            BridgeLog.diag(TAG, "Recovered from transient state=3 (frames flowing)")
        }
    }

    fun connectAndStartStreaming(surface: Surface, width: Int, height: Int, fps: Int) {
        stopped = false
        pendingDisconnect = false
        coldStartRetryCount = 0
        lastState3Ms = 0L
        connectStartMs = SystemClock.uptimeMillis()

        pendingSurface = surface
        pendingWidth = width
        pendingHeight = height
        pendingFps = fps

        if (service != null) {
            maybeStartStreaming()
            return
        }
        val intent = Intent(ACTION_BIND).apply {
            setPackage(PACKAGE_MI_CAMERA)
        }
        try {
            bound = context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
            BridgeLog.d(TAG, "bindService($ACTION_BIND) = $bound")
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "bindService error: ${t.message}", t)
        }
    }

    @Synchronized
    private fun maybeStartStreaming(force: Boolean = false) {
        val rcs = service ?: return
        val surface = pendingSurface ?: return
        if (!surface.isValid || (!force && streaming)) return

        val extras = Bundle().apply {
            putParcelable(KEY_CODEC_SURFACE, surface)
            putInt(KEY_VIDEO_RES_X, pendingWidth)
            putInt(KEY_VIDEO_RES_Y, pendingHeight)
            putInt(KEY_VIDEO_FPS, pendingFps)
        }
        try {
            rcs.startStreaming(clientStub, extras)
            streaming = true
            BridgeLog.d(TAG, "startStreaming sent (${pendingWidth}x${pendingHeight}@${pendingFps}fps, force=$force)")
            // Clear Xiaomi Camera's default 3s RCS timer so immediate capture works out of the box
            setTimerDuration(0)
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "startStreaming failed: ${t.message}")
        }
    }

    fun triggerShutter() {
        val rcs = service ?: return
        try {
            val now = SystemClock.uptimeMillis()
            // Use KEYCODE_CAMERA (27) with SOURCE_KEYBOARD instead of KEYCODE_VOLUME_DOWN,
            // because MiuiCamera's volume key setting can override timer behavior (e.g. fixed 3s countdown).
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CAMERA, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            val up = KeyEvent(now, now + 40, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CAMERA, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            rcs.injectKeyEvent(clientStub, down)
            rcs.injectKeyEvent(clientStub, up)
            BridgeLog.d(TAG, "triggerShutter() injected KEYCODE_CAMERA")
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "triggerShutter failed: ${t.message}")
        }
    }

    fun adjustZoom(zoomIn: Boolean) {
        val rcs = service ?: return
        try {
            rcs.customClientRequest(clientStub, if (zoomIn) REQ_ZOOM_IN else REQ_ZOOM_OUT, Bundle())
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "adjustZoom failed: ${t.message}")
        }
    }

    @Volatile
    private var lastTimerMs: Int = -1

    fun setTimerDuration(rawDuration: Int): Boolean {
        val rcs = service ?: return false
        // WatchCaptureMessage.countDown is an enum in OPPO Watch CameraAssistant:
        //   0 -> off (0ms, immediate)
        //   1 -> 3s  (3000ms)
        //   2 -> 10s (10000ms)
        // Also support raw seconds (3/5/10) or milliseconds (3000/5000/10000).
        val durMs = when (rawDuration) {
            0 -> 0
            1, 3, 3000 -> 3000
            2, 10, 10000 -> 10000
            5, 5000 -> 5000
            else -> if (rawDuration <= 0) 0 else if (rawDuration >= 8 || rawDuration >= 8000) 10000 else 3000
        }
        val changed = (durMs != lastTimerMs)
        try {
            // CameraAgentProvider.call reads Bundle.getInt("timer_duration", -1) in MILLISECONDS: 0 / 3000 / 5000 / 10000
            val b = Bundle().apply { putInt("timer_duration", durMs) }
            val res = rcs.customClientRequest(clientStub, REQ_SET_TIMER, b)
            lastTimerMs = durMs
            BridgeLog.d(TAG, "setTimerDuration(raw=$rawDuration -> ${durMs}ms, changed=$changed, res=$res)")
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "setTimerDuration failed: ${t.message}")
        }
        return changed
    }

    fun stopAndDisconnect() {
        stopped = true
        pendingDisconnect = false
        mainHandler.removeCallbacksAndMessages(null)
        val rcs = service
        if (rcs != null) {
            try {
                if (streaming) {
                    rcs.stopStreaming(clientStub, Bundle())
                }
                rcs.unregister(clientStub)
            } catch (t: Throwable) {
                BridgeLog.e(TAG, "stop/unregister error: ${t.message}")
            }
        }
        streaming = false
        pendingSurface = null
        service = null
        if (bound) {
            try {
                context.unbindService(serviceConnection)
            } catch (_: Throwable) {
            }
            bound = false
        }
    }
}
