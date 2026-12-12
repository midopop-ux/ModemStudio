package com.modemstudio.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.modemstudio.app.ui.ModemStudioApp
import com.modemstudio.app.ui.theme.ModemStudioTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ModemStudioTheme {
                ModemStudioApp()
            }
        }
    }
}
