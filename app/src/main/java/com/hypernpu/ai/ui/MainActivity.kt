package com.hypernpu.ai.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.hypernpu.ai.HyperNpuApp
import com.hypernpu.ai.ui.theme.HyperNpuTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as HyperNpuApp).container
        setContent {
            HyperNpuTheme {
                HyperNpuRoot(container = container)
            }
        }
    }
}
