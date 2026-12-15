package com.jirofetch.app

import android.app.Application
import com.jirofetch.app.service.DownloadRepository

class JiroFetchApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DownloadRepository.refreshLibrary(this)
    }
}
