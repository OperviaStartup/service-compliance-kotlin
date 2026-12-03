package com.opervia.example.serviceCompliance

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.opervia.example.serviceCompliance.app.ServiceComplianceApplication
import com.opervia.example.serviceCompliance.app.navigation.AppNavHost
import com.opervia.example.serviceCompliance.ui.theme.OperviaBackdrop
import com.opervia.example.serviceCompliance.ui.theme.ServiceComplianceKotlinTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        WindowCompat.enableEdgeToEdge(window)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        window.isNavigationBarContrastEnforced = false
        val container = (application as ServiceComplianceApplication).container
        container.offlineSyncScheduler.start()
        setContent {
            ServiceComplianceKotlinTheme {
                OperviaBackdrop { AppNavHost(container) }
            }
        }
    }
}
