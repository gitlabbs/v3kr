package org.vita3k.emulator

import androidx.lifecycle.lifecycleScope
import android.os.Build
import android.os.Bundle
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vita3k.emulator.data.ShaderCacheVault
import org.vita3k.emulator.ui.screens.ShaderPrepareDialog
import java.util.concurrent.atomic.AtomicBoolean
import androidx.appcompat.app.AppCompatActivity
import org.vita3k.emulator.data.AppInfo
import org.vita3k.emulator.data.AppStorage
import org.vita3k.emulator.ui.navigation.AppNavigation
import org.vita3k.emulator.ui.theme.Vita3KTheme
import org.vita3k.emulator.ui.viewmodel.AppsListViewModel
import org.vita3k.emulator.ui.viewmodel.InstallViewModel
import org.vita3k.emulator.ui.viewmodel.SettingsViewModel
import org.vita3k.emulator.ui.viewmodel.UserManagementViewModel

// the saved PKGj queue is resumed once per process, not on every rotation or re-creation
private var pkgjResumeChecked = false

class MainActivity : AppCompatActivity() {
    private val appsListViewModel: AppsListViewModel by viewModels()
    private val installViewModel: InstallViewModel by viewModels()
    private val settingsViewModel: SettingsViewModel by viewModels()
    private val userManagementViewModel: UserManagementViewModel by viewModels()

    private val emulatorLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (launchedFromOutside) {
            // the game was started by a third-party launcher (Beacon...): after it ends go back there, not to the menu
            launchedFromOutside = false
            finishAffinity()
        } else if (appsListViewModel.initialized) {
            appsListViewModel.reloadAppsList()
        }
    }

    // set when the game was started through an outside launcher intent
    private var launchedFromOutside = false

    // the backup shader cache (Download/Vita3R/ShaderCache), see ShaderCacheVault
    private val vaultScope: CoroutineScope = MainScope()
    private val vaultBackupRunning = AtomicBoolean(false)
    private var prepareTarget by mutableStateOf<AppInfo?>(null)

    private var pendingFolderCallback: ((String?) -> Unit)? = null
    private var pendingFileCallback: ((String?) -> Unit)? = null
    private var pendingArchiveFolderCallback: ((List<String>) -> Unit)? = null
    private var pendingInstallFileExtensions: Set<String>? = null
    private var pendingArchiveFolderExtensions: Set<String>? = null
    private var pendingStorageAction: (() -> Unit)? = null

    private val folderPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (StorageAccess.hasStorageAccess(this)) {
            launchPendingStorageAction()
        } else {
            cancelPendingStorageRequest()
        }
    }

    private val manageFolderAccessLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (StorageAccess.hasStorageAccess(this)) {
            launchPendingStorageAction()
        } else {
            cancelPendingStorageRequest()
        }
    }

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val selectedPath = if (result.resultCode == RESULT_OK) {
            result.data?.data?.let { uri -> StorageAccess.resolveUriToPath(this, uri) }
        } else {
            null
        }
        val validatedPath = selectedPath?.takeIf { path ->
            pendingInstallFileExtensions?.let { allowed ->
                StorageAccess.matchesAllowedExtension(path, allowed)
            } ?: true
        }
        dispatchFileResult(validatedPath)
    }

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (pendingArchiveFolderCallback != null) {
            val selectedPaths = if (result.resultCode == RESULT_OK) {
                result.data?.data?.let { treeUri ->
                    StorageAccess.resolveTreeFilePaths(
                        context = this,
                        treeUri = treeUri,
                        allowedExtensions = pendingArchiveFolderExtensions ?: emptySet()
                    )
                } ?: emptyList()
            } else {
                emptyList()
            }
            dispatchArchiveFolderResult(selectedPaths)
            return@registerForActivityResult
        }

        val selectedPath = if (result.resultCode == RESULT_OK) {
            result.data?.data?.let { uri -> StorageAccess.resolveTreeUriToPath(this, uri) }
        } else {
            null
        }
        dispatchFolderResult(selectedPath)
    }

    // notifications first, then the battery exemption (system dialogs must not overlap)
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { askBatteryExemption() }

    private val batteryExemptionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { resumeAfterStartupPermissions() }

    private fun startupPermissionAsks(key: String): Int =
        getSharedPreferences("startup_permissions", MODE_PRIVATE).getInt(key, 0)

    private fun countStartupPermissionAsk(key: String) {
        val prefs = getSharedPreferences("startup_permissions", MODE_PRIVATE)
        prefs.edit().putInt(key, prefs.getInt(key, 0) + 1).apply()
    }

    // asked at the start while they are missing; a person who keeps saying no is left alone after three times
    private fun askStartupPermissions() {
        val notificationsOk = androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()
        if (!notificationsOk && Build.VERSION.SDK_INT >= 33 && startupPermissionAsks("notifications") < 3) {
            countStartupPermissionAsk("notifications")
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            askBatteryExemption()
        }
    }

    // the saved PKGj queue goes on only after the permission dialogs are closed (the PKGj screen would cover them)
    private fun resumeAfterStartupPermissions() {
        if (isFinishing || isDestroyed) return
        // not together with a game started by a launcher: the game would write its saves while they are packed
        if (externalLaunchId == null)
            lifecycleScope.launch { org.vita3k.emulator.data.BackupManager.autoBackupIfDue(applicationContext) }
        // a game asked for by a third-party launcher (Beacon...) starts like a tap on it in the list
        val external = externalLaunchId
        if (external != null) {
            externalLaunchId = null
            if (runCatching { launchWithShaderBackup(external, external) }.isSuccess) {
                launchedFromOutside = true
                return
            }
        }
        resumePkgjQueueIfAny()
    }

    private var externalLaunchId: String? = null

    private fun askBatteryExemption() {
        val ignoring = runCatching {
            (getSystemService(POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(packageName)
        }.getOrDefault(true)
        if (ignoring || startupPermissionAsks("battery") >= 3) {
            resumeAfterStartupPermissions()
            return
        }
        countStartupPermissionAsk("battery")
        val request = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(android.net.Uri.parse("package:$packageName"))
        try {
            batteryExemptionLauncher.launch(request)
        } catch (_: Exception) {
            // no such screen on this device: the settings section still has the button
            resumeAfterStartupPermissions()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val decor = window.decorView
        for (d in longArrayOf(100, 400, 1000)) {
            decor.postDelayed({ androidx.core.view.ViewCompat.requestApplyInsets(decor) }, d)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        prepareFrontendRuntime()
        setTheme(R.style.Theme_Vita3K)
        org.vita3k.emulator.ui.bigpicture.BigPicture.init(this)
        lifecycleScope.launch {
            appPad.acts.collect { act ->
                org.vita3k.emulator.ui.components.PadNav.send(act) { e -> dispatchKeyEvent(e) }
            }
        }

        val storagePath = AppStorage.storageRootPath(this)
        appsListViewModel.initialize(storagePath)

        // unfinished PKGj downloads (saved queue) continue by themselves when the app is opened
        // (after the permission requests, see askStartupPermissions)
        externalLaunchId = Emulator.externalTitleId(this, intent)
        if (savedInstanceState == null && (externalLaunchId != null || (!pkgjResumeChecked && intent?.action == Intent.ACTION_MAIN))) {
            pkgjResumeChecked = true
            Handler(Looper.getMainLooper()).postDelayed({
                // the activity may be gone (rotation right after the start): a destroyed activity must not launch anything
                if (!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
                    askStartupPermissions()
            }, 800)
        }

        setContent {
            Vita3KTheme {
                AppNavigation(
                    appsListViewModel = appsListViewModel,
                    installViewModel = installViewModel,
                    settingsViewModel = settingsViewModel,
                    userManagementViewModel = userManagementViewModel,
                    onAppLaunch = { app -> launchWithShaderBackup(app.titleId, app.title) },
                    onCreateAppShortcut = { app -> createAppShortcut(app) },
                    onPrepareGame = { app -> prepareTarget = app }
                )
                org.vita3k.emulator.ui.components.PadFilePickerHost()
                prepareTarget?.let { app ->
                    ShaderPrepareDialog(
                        app = app,
                        onLaunch = {
                            prepareTarget = null
                            launchApp(app.titleId, app.title)
                        },
                        onDismiss = { prepareTarget = null }
                    )
                }
            }
        }
    }

    fun requestStorageFolderChange(onResult: (String?) -> Unit) {
        requestFolderPath(onResult)
    }

    fun requestFolderPath(onResult: (String?) -> Unit) {
        pendingFolderCallback = onResult
        pendingFileCallback = null
        pendingArchiveFolderCallback = null
        pendingInstallFileExtensions = null
        pendingArchiveFolderExtensions = null
        pendingStorageAction = { launchFolderPicker() }
        ensureStorageAccess()
    }

    fun requestFilePath(mimeTypes: Array<String>, onResult: (String?) -> Unit) {
        pendingFileCallback = onResult
        pendingFolderCallback = null
        pendingArchiveFolderCallback = null
        pendingInstallFileExtensions = null
        pendingArchiveFolderExtensions = null
        pendingStorageAction = { launchFilePicker(mimeTypes) }
        ensureStorageAccess()
    }

    fun requestInstallFilePath(
        allowedExtensions: Set<String>,
        onResult: (String?) -> Unit
    ) {
        pendingFileCallback = onResult
        pendingFolderCallback = null
        pendingArchiveFolderCallback = null
        pendingInstallFileExtensions = allowedExtensions
        pendingArchiveFolderExtensions = null
        pendingStorageAction = { launchInstallFilePicker() }
        ensureStorageAccess()
    }

    fun requestArchiveFolderPaths(
        allowedExtensions: Set<String>,
        onResult: (List<String>) -> Unit
    ) {
        pendingFileCallback = null
        pendingFolderCallback = null
        pendingArchiveFolderCallback = onResult
        pendingInstallFileExtensions = null
        pendingArchiveFolderExtensions = allowedExtensions
        pendingStorageAction = { launchInstallFolderPicker() }
        ensureStorageAccess()
    }

    // Big Picture takes the gamepad (buttons and sticks) while it is on screen
    // Everywhere else in the app the gamepad works like a TV remote: D-pad / left stick move the focus, A presses,
    // B goes back (dialogs and menus do the same inside their own windows, see PadWindowKeys)
    private val appPad = org.vita3k.emulator.ui.bigpicture.PadActs()

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        org.vita3k.emulator.ui.components.PadInput.noteTouch(event)
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        org.vita3k.emulator.ui.components.PadInput.noteKey(event)
        if (org.vita3k.emulator.ui.bigpicture.BigPicture.onKey(event)) return true
        if (appPad.onKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        if (org.vita3k.emulator.ui.bigpicture.BigPicture.onMotion(event)) return true
        if (appPad.onMotion(event)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onPause() {
        appPad.visible = false
        appPad.releaseAll()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        appPad.visible = true
        prepareFrontendRuntime()
        backupShaderCache()
    }

    override fun onDestroy() {
        vaultScope.cancel()
        super.onDestroy()
    }

    // after a game (and on every return to the list) the new shaders go to the backup folder; only missing files are copied
    private fun backupShaderCache() {
        if (!vaultBackupRunning.compareAndSet(false, true)) return
        vaultScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    runCatching { ShaderCacheVault.backupAll(applicationContext) }
                }
            } finally {
                vaultBackupRunning.set(false)
            }
        }
    }

    // the backup cache is copied back before the game starts: the emulator reads its cache while launching
    private fun launchWithShaderBackup(titleId: String, appTitle: String) {
        vaultScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { ShaderCacheVault.restoreTitle(applicationContext, titleId) }
            }
            if (!isFinishing && !isDestroyed) launchApp(titleId, appTitle)
        }
    }

    private fun ensureStorageAccess() {
        if (StorageAccess.hasStorageAccess(this)) {
            launchPendingStorageAction()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manageFolderAccessLauncher.launch(StorageAccess.createManageAllFilesIntent(this))
            return
        }

        folderPermissionLauncher.launch(StorageAccess.missingStoragePermissions(this))
    }

    private fun resumePkgjQueueIfAny() {
        if (isFinishing || isDestroyed) return
        if (runCatching { NativeLib.isAppRunning() }.getOrDefault(false)) return
        val count = runCatching { NativeLib.getPkgjSavedQueueCount() }.getOrDefault(0)
        if (count <= 0) return
        // resume once per state of the queue file: if the person closed the store, it does not pop up at every start
        val stamp = runCatching { NativeLib.getPkgjSavedQueueStamp() }.getOrDefault(0L)
        val prefs = getSharedPreferences("pkgj_resume", MODE_PRIVATE)
        if (stamp != 0L && prefs.getLong("stamp", 0L) == stamp) return
        Toast.makeText(this, getString(R.string.pkgj_resume_toast, count), Toast.LENGTH_LONG).show()
        // remembered only when the launch went through
        if (runCatching { launchApp("PKGJ00000", "PKGj") }.isSuccess) {
            prefs.edit().putLong("stamp", stamp).apply()
        }
    }

    private fun launchApp(titleId: String, appTitle: String) {
        emulatorLauncher.launch(Emulator.createLaunchIntent(this, titleId, appTitle))
    }

    private fun createAppShortcut(app: AppInfo) {
        val created = Emulator.createShortcut(this, app.titleId, app.title, app.iconFile)
        val messageResId = if (created) {
            R.string.shortcut_create_requested
        } else {
            R.string.shortcut_create_unsupported
        }
        Toast.makeText(this, getString(messageResId), Toast.LENGTH_SHORT).show()
    }

    /**
     * With the gamepad in use (and access to all files) the app's own chooser replaces the system one;
     * both end in the same path-based result handlers.
     */
    private fun tryOwnPicker(folder: Boolean): Boolean {
        if (!org.vita3k.emulator.ui.components.PadInput.pad || !StorageAccess.hasStorageAccess(this)) return false
        val extensions = (if (folder) pendingArchiveFolderExtensions else pendingInstallFileExtensions) ?: emptySet()
        org.vita3k.emulator.ui.components.PadPicker.pick(folder, extensions) { path ->
            when {
                folder && pendingArchiveFolderCallback != null -> dispatchArchiveFolderResult(
                    path?.let { org.vita3k.emulator.ui.components.PadPicker.filesIn(java.io.File(it), extensions) } ?: emptyList()
                )
                folder -> dispatchFolderResult(path)
                else -> dispatchFileResult(path)
            }
        }
        return true
    }

    private fun launchFilePicker(mimeTypes: Array<String>) {
        if (tryOwnPicker(false)) return
        filePickerLauncher.launch(StorageAccess.createFilePickerIntent(mimeTypes))
    }

    private fun launchInstallFilePicker() {
        if (tryOwnPicker(false)) return
        filePickerLauncher.launch(StorageAccess.createInstallFilePickerIntent())
    }

    private fun launchFolderPicker() {
        if (tryOwnPicker(true)) return
        folderPickerLauncher.launch(StorageAccess.createFolderPickerIntent())
    }

    private fun launchInstallFolderPicker() {
        if (tryOwnPicker(true)) return
        folderPickerLauncher.launch(StorageAccess.createInstallFolderPickerIntent())
    }

    private fun launchPendingStorageAction() {
        val action = pendingStorageAction ?: return
        pendingStorageAction = null
        action.invoke()
    }

    private fun cancelPendingStorageRequest() {
        pendingStorageAction = null
        dispatchFileResult(null)
        dispatchFolderResult(null)
        dispatchArchiveFolderResult(emptyList())
    }

    private fun dispatchFolderResult(path: String?) {
        val callback = pendingFolderCallback
        pendingFolderCallback = null
        callback?.invoke(path?.takeIf { it.isNotBlank() })
    }

    private fun dispatchFileResult(path: String?) {
        val callback = pendingFileCallback
        pendingFileCallback = null
        pendingInstallFileExtensions = null
        callback?.invoke(path?.takeIf { it.isNotBlank() })
    }

    private fun dispatchArchiveFolderResult(paths: List<String>) {
        val callback = pendingArchiveFolderCallback
        pendingArchiveFolderCallback = null
        pendingArchiveFolderExtensions = null
        callback?.invoke(paths)
    }

    private fun prepareFrontendRuntime() {
        NativeLib.prepareFrontend()
    }
}
