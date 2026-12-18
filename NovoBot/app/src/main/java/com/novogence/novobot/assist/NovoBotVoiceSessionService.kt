package com.novogence.novobot.assist

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.novogence.novobot.MainActivity

class NovoBotVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = NovoBotVoiceSession(this)
}

/**
 * Handles system digital assistant triggers (power button long-press / corner swipe)
 * by launching NovoBot directly into Voice / Hands-Free mode.
 */
class NovoBotVoiceSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_ASSIST
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(MainActivity.EXTRA_START_HANDS_FREE, true)
        }
        try {
            context.startActivity(launchIntent)
        } catch (_: Exception) {
            // Ignore if blocked by keyguard
        }
        finish()
    }
}
