package com.omnibackup.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.omnibackup.app.ui.OmniBackupApp
import com.omnibackup.app.ui.theme.OmniBackupTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OmniBackupTheme {
                OmniBackupApp()
            }
        }
    }
}
