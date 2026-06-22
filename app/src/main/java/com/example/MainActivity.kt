package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import com.example.ui.GitSyncApp
import com.example.ui.GitSyncViewModel
import com.example.ui.GitSyncViewModelFactory
import com.example.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    
    val viewModel = ViewModelProvider(
        this, 
        GitSyncViewModelFactory(applicationContext)
    )[GitSyncViewModel::class.java]

    setContent {
      MyApplicationTheme {
        GitSyncApp(viewModel)
      }
    }
  }
}
