package com.novogence.novoring

import android.app.Application
import com.novogence.novoring.service.RingController

class NovoRingApplication : Application() {
    lateinit var controller: RingController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = RingController(this)
    }
}
