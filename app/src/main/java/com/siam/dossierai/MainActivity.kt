package com.siam.dossierai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.siam.dossierai.ui.DossierAppRoot
import com.siam.dossierai.ui.theme.DossierAITheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            DossierAITheme {
                DossierAppRoot()
            }
        }
    }
}