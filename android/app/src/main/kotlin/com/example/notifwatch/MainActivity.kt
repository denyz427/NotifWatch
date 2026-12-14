package com.example.notifwatch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.notifwatch.data.ConnectionTester
import com.example.notifwatch.system.PermissionState
import com.example.notifwatch.ui.main.MainRoute
import com.example.notifwatch.ui.main.MainViewModel
import com.example.notifwatch.ui.theme.NotifWatchTheme

/** The main screen. Never rename: home-screen icons point to this class. */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val graph = appGraph
        val app = application
        setContent {
            NotifWatchTheme {
                val viewModel = viewModel { MainViewModel(graph, ConnectionTester(app)) { PermissionState.read(app) } }
                MainRoute(viewModel)
            }
        }
    }
}
