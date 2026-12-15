package com.xingrui.manager

import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import android.media.MediaPlayer
import android.util.Log
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import java.io.File

/** Looped, silent MP4 wallpaper renderer used by Android's own live-wallpaper preview/confirmation. */
class VideoWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = VideoEngine()

    private companion object { const val TAG = "XrVideoWallpaper" }

    private inner class VideoEngine : Engine() {
        private var player: MediaPlayer? = null
        private val main = Handler(Looper.getMainLooper())
        private val preferences by lazy { getSharedPreferences(VideoWallpaperPrefs.FILE, MODE_PRIVATE) }
        private var surface: SurfaceHolder? = null
        private var loadedPath: String? = null
        private var destroyed = false
        private val reload = Runnable {
            val holder = surface
            if (!destroyed && holder?.surface?.isValid == true &&
                preferences.getString(VideoWallpaperPrefs.VIDEO_PATH, null) != loadedPath) startVideo(holder)
        }
        private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == VideoWallpaperPrefs.VIDEO_PATH) main.post(reload)
        }

        override fun onCreate(holder: SurfaceHolder) {
            super.onCreate(holder)
            preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        }
        // Treat a newly-created surface as visible until WallpaperManager reports otherwise.
        // MIUI's live-wallpaper preview can deliver the surface before its first visibility event.
        private var visible = true

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            if (visible) reload.run()
            Log.i(TAG, "visibility=$visible")
            val active = player ?: return
            runCatching { if (visible && isPrepared && !active.isPlaying) active.start() else if (!visible && isPrepared && active.isPlaying) active.pause() }
        }

        private var isPrepared = false

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            surface = holder
            Log.i(TAG, "surface created valid=${holder.surface.isValid}")
            startVideo(holder)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            runCatching { player?.setSurface(holder.surface) }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            surface = null
            Log.i(TAG, "surface destroyed")
            stopVideo()
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            destroyed = true
            surface = null
            preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
            main.removeCallbacks(reload)
            stopVideo()
            super.onDestroy()
        }

        private fun startVideo(holder: SurfaceHolder) {
            stopVideo()
            val path = getSharedPreferences(VideoWallpaperPrefs.FILE, MODE_PRIVATE)
                .getString(VideoWallpaperPrefs.VIDEO_PATH, null)
            if (path.isNullOrBlank() || !File(path).isFile) {
                fail("找不到已选中的视频壁纸文件")
                return
            }
            loadedPath = path
            val next = MediaPlayer()
            player = next
            try {
                next.isLooping = true
                next.setVolume(0f, 0f)
                next.setOnPreparedListener { media ->
                    if (player === media) {
                        if (!holder.surface.isValid) return@setOnPreparedListener
                        isPrepared = true
                        Log.i(TAG, "video prepared; visible=$visible size=${media.videoWidth}x${media.videoHeight}")
                        runCatching { media.setSurface(holder.surface); if (visible) media.start() }
                            .onFailure { fail("视频解码已就绪，但无法开始播放：${it.message.orEmpty()}") }
                    }
                }
                next.setOnErrorListener { media, what, extra ->
                    Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                    if (player === media) {
                        fail("此 MP4 编码无法在本机动态壁纸中播放（$what/$extra）")
                        stopVideo()
                    }
                    true
                }
                next.setOnInfoListener { _, what, extra ->
                    Log.d(TAG, "MediaPlayer info what=$what extra=$extra")
                    false
                }
                next.setDataSource(path)
                next.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                // setDisplay() asks the wallpaper SurfaceHolder to change its keep-screen-on
                // flag, which WallpaperService rejects. A raw Surface avoids that side effect.
                next.setSurface(holder.surface)
                getSharedPreferences(VideoWallpaperPrefs.FILE, MODE_PRIVATE).edit()
                    .remove(VideoWallpaperPrefs.LAST_ERROR).apply()
                Log.i(TAG, "prepare video bytes=${File(path).length()}")
                next.prepareAsync()
            } catch (error: Exception) {
                fail("无法打开视频壁纸：${error.message.orEmpty()}")
                stopVideo()
            }
        }

        private fun fail(message: String) {
            Log.e(TAG, message)
            getSharedPreferences(VideoWallpaperPrefs.FILE, MODE_PRIVATE).edit()
                .putString(VideoWallpaperPrefs.LAST_ERROR, message).apply()
        }

        private fun stopVideo() {
            loadedPath = null
            val old = player ?: return
            player = null
            isPrepared = false
            runCatching { old.setOnPreparedListener(null); old.setOnErrorListener(null); old.reset(); old.release() }
        }
    }
}

internal object VideoWallpaperPrefs {
    const val FILE = "wallpaper"
    const val VIDEO_PATH = "selected_video"
    const val LAST_ERROR = "last_video_error"
}
