package com.novogence.novobot

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class NovoBotApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
    }
}
