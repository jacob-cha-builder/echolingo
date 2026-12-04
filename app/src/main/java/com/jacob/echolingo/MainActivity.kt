package com.jacob.echolingo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.jacob.echolingo.data.AppDatabase
import com.jacob.echolingo.data.Settings
import com.jacob.echolingo.llm.Coach
import com.jacob.echolingo.ui.CollectScreen
import com.jacob.echolingo.ui.PatternsScreen
import com.jacob.echolingo.ui.ReviewScreen
import com.jacob.echolingo.ui.TalkScreen
import com.jacob.echolingo.ui.TalkState
import com.jacob.echolingo.ui.rememberTts

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme { EchoLingoApp() } }
    }
}

private val tabs = listOf("📚" to "복습", "💬" to "말하기", "🧩" to "패턴", "🎙" to "수집")

@androidx.compose.runtime.Composable
private fun EchoLingoApp() {
    val context = LocalContext.current
    val db = remember { AppDatabase.get(context) }
    val settings = remember { Settings(context) }
    val coach = remember { Coach(context.applicationContext, settings) }
    val talkState = remember { TalkState() }
    val speak = rememberTts()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, (icon, label) ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Text(icon) },
                        label = { Text(label) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when (tab) {
                0 -> ReviewScreen(db, settings, coach, speak)
                1 -> TalkScreen(db, coach, speak, talkState)
                2 -> PatternsScreen(db, coach, speak)
                else -> CollectScreen(db, settings)
            }
        }
    }
}
