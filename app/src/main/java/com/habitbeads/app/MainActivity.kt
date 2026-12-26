package com.habitbeads.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        com.habitbeads.app.data.DatabaseProvider.tracker(this).resume()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { HabitBeadsApp() }
    }
}
