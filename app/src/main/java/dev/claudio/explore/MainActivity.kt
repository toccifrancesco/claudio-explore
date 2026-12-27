package dev.claudio.explore

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import dev.claudio.design.ClaudioTheme
import dev.claudio.explore.ui.ExploreRoot
import dev.claudio.explore.ui.ExploreViewModel

class MainActivity : ComponentActivity() {
    private val container get() = (application as ExploreApp).container
    private val vm: ExploreViewModel by viewModels { ExploreViewModel.factory(container) }
    private val granted = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(Color.BLACK),
        )
        super.onCreate(savedInstanceState)
        granted.value = Environment.isExternalStorageManager()
        vm.macros // made now, so a check on opening can show its questions here
        setContent {
            ClaudioTheme {
                ExploreRoot(vm, granted.value, onGrant = ::askAllFiles, onExit = ::finish)
                // A macro that runs on its own reports with a notification: ask once, when one is set.
                val ask by vm.macros.askNotifications.collectAsState()
                LaunchedEffect(ask) {
                    if (ask) {
                        vm.macros.notificationsAsked()
                        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
            }
        }
        handle(intent)
    }

    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** From a notification of a macro that ran on its own. */
    private fun handle(intent: Intent?) {
        intent ?: return
        val review = intent.getLongExtra(AutoRuns.EXTRA_REVIEW, 0L)
        val putBack = intent.getLongExtra(AutoRuns.EXTRA_PUT_BACK, 0L)
        val note = intent.getIntExtra(AutoRuns.EXTRA_NOTE, 0)
        intent.removeExtra(AutoRuns.EXTRA_REVIEW)
        intent.removeExtra(AutoRuns.EXTRA_PUT_BACK)
        intent.removeExtra(AutoRuns.EXTRA_NOTE)
        if (note != 0) getSystemService(android.app.NotificationManager::class.java).cancel(note)
        if (review != 0L) vm.macros.reviewById(review)
        if (putBack != 0L) vm.macros.putBack(putBack)
    }

    override fun onResume() {
        super.onResume()
        val now = Environment.isExternalStorageManager()
        if (now != granted.value) granted.value = now
        if (now) vm.refresh()
    }

    override fun onStart() {
        super.onStart()
        container.onForeground()
    }

    override fun onStop() {
        super.onStop()
        vm.keepDraft()
        container.onBackground()
    }

    private fun askAllFiles() {
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
        runCatching { startActivity(intent) }.onFailure {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }
}
