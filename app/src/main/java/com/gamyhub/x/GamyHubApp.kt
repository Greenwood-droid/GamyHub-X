package com.gamyhub.x

import android.app.Application
import com.gamyhub.x.data.AppSettings
import com.gamyhub.x.data.ProfileRepository
import com.gamyhub.x.engine.BackendManager
import com.gamyhub.x.ui.LocaleHelper

class GamyHubApp : Application() {

    lateinit var settings: AppSettings
        private set

    lateinit var profileRepository: ProfileRepository
        private set

    lateinit var backendManager: BackendManager
        private set

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        LocaleHelper.applyLanguage(settings.languageCode)
        profileRepository = ProfileRepository(this)
        backendManager = BackendManager(this, settings)
    }
}
