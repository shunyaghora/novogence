package com.novogence.novochat

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class NovoChatApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
    }
}
