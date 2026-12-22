package com.onetapmanager.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.onetapmanager.app.ui.nav.AppNav
import com.onetapmanager.app.ui.theme.OneTapTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OneTapTheme {
                AppNav()
            }
        }
    }
}
