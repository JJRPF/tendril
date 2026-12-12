package com.jjrpf.tendril

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.jjrpf.tendril.ui.TendrilApp
import com.jjrpf.tendril.ui.TendrilTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TendrilTheme {
                TendrilApp(vm)
            }
        }
    }
}
