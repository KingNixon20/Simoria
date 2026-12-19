package com.simoria.audio

import android.content.Context
import android.media.MediaPlayer
import android.util.Log
import com.simoria.R

/**
 * Loops the main-menu theme (res/raw/mainmenu.mp3) while the title screen
 * is showing. Kept separate from [HarmonicSynth] so gameplay chimes and menu
 * music have independent lifecycles; both respect the shared audio mute.
 */
class MenuMusicPlayer {
    private var player: MediaPlayer? = null
    private var muted = false

    fun play(context: Context) {
        val existing = player
        if (existing != null) {
            runCatching { if (!existing.isPlaying) existing.start() }
                .onFailure { Log.w(TAG, "menu music resume failed", it) }
            return
        }
        runCatching {
            val mp = MediaPlayer.create(context.applicationContext, R.raw.mainmenu)
            if (mp == null) {
                Log.w(TAG, "menu music unavailable")
                return
            }
            mp.isLooping = true
            val vol = if (muted) 0f else VOLUME
            mp.setVolume(vol, vol)
            mp.start()
            player = mp
        }.onFailure { Log.w(TAG, "menu music start failed", it) }
    }

    fun pause() {
        val p = player ?: return
        runCatching { if (p.isPlaying) p.pause() }
            .onFailure { Log.w(TAG, "menu music pause failed", it) }
    }

    fun stop() {
        val p = player ?: return
        player = null
        runCatching { if (p.isPlaying) p.stop() }
        runCatching { p.release() }
    }

    fun setMuted(mute: Boolean) {
        muted = mute
        val vol = if (mute) 0f else VOLUME
        runCatching { player?.setVolume(vol, vol) }
    }

    fun release() = stop()

    companion object {
        private const val TAG = "MenuMusic"
        private const val VOLUME = 0.55f
    }
}
