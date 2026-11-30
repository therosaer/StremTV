package dev.stremtv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import dev.stremtv.ui.AppRoot
import dev.stremtv.ui.AppViewModel
import dev.stremtv.ui.StremTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels {
        AppViewModel.factory((application as StremApp).repository)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { StremTheme { AppRoot(vm) } }
    }
}
