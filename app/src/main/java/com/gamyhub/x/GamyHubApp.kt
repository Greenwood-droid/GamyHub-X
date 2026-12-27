package com.gamyhub.x

import android.app.Application
import com.gamyhub.x.data.AppSettings
import com.gamyhub.x.data.ProfileRepository
import com.gamyhub.x.engine.BackendManager
import com.gamyhub.x.ui.LocaleHelper
import com.gamyhub.x.util.AppLogger

class GamyHubApp : Application() {

    lateinit var settings: AppSettings
        private set

    lateinit var profileRepository: ProfileRepository
        private set

    lateinit var backendManager: BackendManager
        private set

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        settings = AppSettings(this)
        LocaleHelper.applyLanguage(settings.languageCode)
        profileRepository = ProfileRepository(this)
        backendManager = BackendManager(this, settings)
        AppLogger.i("App", "Loaded ${profileRepository.getAll().size} profile(s), backend=${settings.backendMode}")
    }
}
