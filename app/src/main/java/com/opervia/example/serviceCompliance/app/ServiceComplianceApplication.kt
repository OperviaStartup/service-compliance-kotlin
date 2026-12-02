package com.opervia.example.serviceCompliance.app

import android.app.Application
import com.opervia.example.serviceCompliance.BuildConfig

class ServiceComplianceApplication : Application() {
    val container by lazy { AppContainer(this, BuildConfig.API_BASE_URL) }
}
