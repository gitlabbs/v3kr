package org.vita3k.emulator.ui.viewmodel

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.vita3k.emulator.InstallServiceController
import org.vita3k.emulator.R
import org.vita3k.emulator.data.ExtensionInstaller
import org.vita3k.emulator.data.TranslationCatalog
import org.vita3k.emulator.data.TranslationInstaller
import org.vita3k.emulator.data.InstallRepository
import java.io.File

enum class InstallType {
    FIRMWARE, PKG, ARCHIVE, LICENSE, EXTENSION, TRANSLATION
}

enum class InstallResultStatus {
    SUCCESS, PARTIAL, ERROR
}

data class DeleteSourceOption(
    val label: String,
    val paths: List<String>
)

data class InstallResult(
    val status: InstallResultStatus,
    val message: String,
    val deleteOptions: List<DeleteSourceOption> = emptyList()
)

class InstallViewModel(application: Application) : AndroidViewModel(application) {

    private fun str(@StringRes id: Int, vararg args: Any): String =
        getApplication<Application>().getString(id, *args)

    var showInstallSheet by mutableStateOf(false)
        private set
    var installing by mutableStateOf(false)
        private set
    var progress by mutableStateOf(0)
        private set
    var statusMessage by mutableStateOf("")
        private set
    var installResult by mutableStateOf<InstallResult?>(null)
        private set
    var showPkgLicenseDialog by mutableStateOf(false)
        private set
    var completedInstallToken by mutableStateOf(0L)
        private set

    private var pendingPkgPath: String? = null
    private var pendingPkgLicensePath: String? = null
    private var lastObservedCompletionId = 0L

    init {
        viewModelScope.launch {
            InstallServiceController.state.collectLatest { state ->
                if (state.operationId == 0L) {
                    return@collectLatest
                }

                installing = state.installing
                progress = state.progress
                statusMessage = state.statusMessage
                installResult = state.installResult

                if (!state.installing && state.installResult != null && state.operationId != lastObservedCompletionId) {
                    lastObservedCompletionId = state.operationId
                    completedInstallToken = state.operationId
                }
            }
        }
    }

    fun showSheet() {
        showInstallSheet = true
    }

    fun hideSheet() {
        showInstallSheet = false
    }

    fun confirmInstallResult(selectedDeleteOptions: List<DeleteSourceOption>) {
        val paths = selectedDeleteOptions
            .flatMap(DeleteSourceOption::paths)
            .filter(String::isNotBlank)
            .distinct()

        installResult = null
        InstallServiceController.clearResult()
        if (paths.isEmpty()) {
            return
        }

        viewModelScope.launch {
            paths.forEach { path ->
                runCatching { File(path).delete() }
            }
        }
    }

    fun installFirmware(path: String) {
        InstallServiceController.clearResult()
        InstallServiceController.startFirmware(getApplication(), path)
    }

    fun onPkgPicked(path: String) {
        InstallServiceController.clearResult()
        pendingPkgLicensePath = null
        beginInstall(R.string.install_status_preparing)
        viewModelScope.launch {
            try {
                pendingPkgPath = path
                val autoZrif = InstallRepository.findPkgZrif(path)
                installing = false
                if (autoZrif.isNotEmpty()) {
                    confirmPkgInstall(autoZrif)
                } else {
                    showPkgLicenseDialog = true
                }
            } catch (e: Exception) {
                pendingPkgPath = null
                pendingPkgLicensePath = null
                installing = false
                installResult = InstallResult(
                    status = InstallResultStatus.ERROR,
                    message = str(R.string.install_error_generic, e.message ?: ""),
                    deleteOptions = sourceDeleteOptions(
                        deleteOption(R.string.install_delete_package_file, path)
                    )
                )
            }
        }
    }

    fun onPkgLicenseFilePicked(path: String) {
        pendingPkgLicensePath = path
        viewModelScope.launch {
            try {
                val zrif = InstallRepository.convertRifToZrif(path)
                if (zrif.isEmpty()) {
                    installResult = InstallResult(
                        status = InstallResultStatus.ERROR,
                        message = str(R.string.install_error_read_license),
                        deleteOptions = sourceDeleteOptions(
                            deleteOption(R.string.install_delete_package_file, pendingPkgPath),
                            deleteOption(R.string.install_delete_license_file, path)
                        )
                    )
                    cancelPkgInstall()
                    return@launch
                }

                confirmPkgInstall(zrif)
            } catch (e: Exception) {
                installResult = InstallResult(
                    status = InstallResultStatus.ERROR,
                    message = str(R.string.install_error_generic, e.message ?: ""),
                    deleteOptions = sourceDeleteOptions(
                        deleteOption(R.string.install_delete_package_file, pendingPkgPath),
                        deleteOption(R.string.install_delete_license_file, path)
                    )
                )
                cancelPkgInstall()
            }
        }
    }

    fun confirmPkgInstall(zrif: String) {
        showPkgLicenseDialog = false
        val path = pendingPkgPath ?: run {
            installResult = InstallResult(
                status = InstallResultStatus.ERROR,
                message = str(R.string.install_error_pkg_path_lost)
            )
            pendingPkgLicensePath = null
            return
        }
        val licensePath = pendingPkgLicensePath
        pendingPkgPath = null
        pendingPkgLicensePath = null
        InstallServiceController.clearResult()
        InstallServiceController.startPkg(getApplication(), path, zrif, licensePath)
    }

    fun cancelPkgInstall() {
        showPkgLicenseDialog = false
        pendingPkgPath = null
        pendingPkgLicensePath = null
    }

    fun installArchive(path: String) {
        InstallServiceController.clearResult()
        InstallServiceController.startArchive(getApplication(), path)
    }

    fun installArchiveFolder(paths: List<String>) {
        InstallServiceController.clearResult()
        InstallServiceController.startArchiveFolder(getApplication(), paths)
    }

    fun installExtension(path: String) {
        InstallServiceController.clearResult()
        beginInstall(R.string.extension_status_unpacking)
        viewModelScope.launch {
            val result = ExtensionInstaller.install(getApplication(), path) { percent, status ->
                progress = percent
                if (status.isNotEmpty()) statusMessage = status
            }
            installing = false
            installResult = when (result) {
                is ExtensionInstaller.Result.Success -> InstallResult(
                    status = InstallResultStatus.SUCCESS,
                    message = str(R.string.extension_result_success, result.name, result.version)
                )
                is ExtensionInstaller.Result.Failure -> InstallResult(
                    status = InstallResultStatus.ERROR,
                    message = str(
                        when (result.reason) {
                            ExtensionInstaller.Reason.NOT_AN_EXTENSION -> R.string.extension_error_not_extension
                            ExtensionInstaller.Reason.BAD_MANIFEST -> R.string.extension_error_manifest
                            ExtensionInstaller.Reason.UNSAFE_PATH -> R.string.extension_error_unsafe
                            ExtensionInstaller.Reason.TOO_LARGE -> R.string.extension_error_too_large
                            ExtensionInstaller.Reason.APP_INSTALL_FAILED -> R.string.extension_error_app
                            ExtensionInstaller.Reason.IO_ERROR -> R.string.extension_error_io
                        }
                    )
                )
            }
            completedInstallToken = System.nanoTime()
        }
    }

    fun installTranslation(path: String) {
        InstallServiceController.clearResult()
        beginInstall(R.string.translation_status_unpacking)
        viewModelScope.launch { runTranslationInstall(path) }
    }

    /** Downloads a translation of the catalog, checks it and installs it like a picked archive. */
    fun installTranslationFromCatalog(entry: TranslationCatalog.Entry) {
        InstallServiceController.clearResult()
        beginInstall(R.string.translation_status_downloading)
        viewModelScope.launch {
            val download = TranslationCatalog.download(getApplication(), entry) { percent -> progress = percent }
            when (download) {
                is TranslationCatalog.Download.Failed -> {
                    installing = false
                    installResult = InstallResult(
                        status = InstallResultStatus.ERROR,
                        message = str(if (download.checksum) R.string.translation_error_checksum else R.string.translation_error_download)
                    )
                    completedInstallToken = System.nanoTime()
                }
                is TranslationCatalog.Download.Done -> {
                    statusMessage = str(R.string.translation_status_unpacking)
                    progress = 0
                    try {
                        runTranslationInstall(download.file.path)
                    } finally {
                        download.file.delete()
                    }
                }
            }
        }
    }

    private suspend fun runTranslationInstall(path: String) {
        run {
            val result = TranslationInstaller.install(getApplication(), path) { percent, status ->
                progress = percent
                if (status.isNotEmpty()) statusMessage = status
            }
            installing = false
            installResult = when (result) {
                is TranslationInstaller.Result.Success -> InstallResult(
                    status = InstallResultStatus.SUCCESS,
                    message = buildString {
                        if (result.titles.isNotEmpty())
                            append(str(R.string.translation_result_success, result.titles.joinToString(", "), result.files))
                        fun list(items: List<String>) = items.take(6).joinToString("\n") { "• $it" } +
                            if (items.size > 6) "\n…" else ""
                        if (result.replacedNow.isNotEmpty())
                            append("\n\n").append(str(R.string.translation_result_replaced)).append("\n").append(list(result.replacedNow))
                        if (result.addedNow.isNotEmpty())
                            append("\n\n").append(str(R.string.translation_result_added)).append("\n").append(list(result.addedNow))
                        if (result.plugins.isNotEmpty()) {
                            if (isNotEmpty()) append("\n\n")
                            append(str(R.string.translation_result_plugin, result.plugins.joinToString(", ")))
                            append("\n")
                            append(
                                if (result.configTitles.isEmpty()) str(R.string.translation_result_plugin_noconfig)
                                else str(R.string.translation_result_plugin_config, result.configTitles.joinToString(", "))
                            )
                        }
                    }
                )
                is TranslationInstaller.Result.Failure -> InstallResult(
                    status = InstallResultStatus.ERROR,
                    message = when (result.reason) {
                        TranslationInstaller.Reason.NO_TRANSLATION_FOUND -> str(R.string.translation_error_not_found)
                        TranslationInstaller.Reason.GAME_NOT_INSTALLED -> str(R.string.translation_error_no_game, result.detail)
                        TranslationInstaller.Reason.UNSAFE_PATH -> str(R.string.extension_error_unsafe)
                        TranslationInstaller.Reason.TOO_LARGE -> str(R.string.extension_error_too_large)
                        TranslationInstaller.Reason.IO_ERROR -> str(R.string.translation_error_io)
                    }
                )
            }
            completedInstallToken = System.nanoTime()
        }
    }

    fun installLicense(path: String) {
        InstallServiceController.clearResult()
        InstallServiceController.startLicenseFile(getApplication(), path)
    }

    fun installLicenseFromZrif(zrif: String) {
        InstallServiceController.clearResult()
        InstallServiceController.startLicenseZrif(getApplication(), zrif)
    }

    private fun beginInstall(@StringRes statusResId: Int) {
        installResult = null
        installing = true
        progress = 0
        statusMessage = str(statusResId)
    }

    private fun deleteOption(@StringRes labelResId: Int, path: String?): DeleteSourceOption? =
        deleteOption(labelResId, listOfNotNull(path))

    private fun deleteOption(
        @StringRes labelResId: Int,
        paths: List<String>
    ): DeleteSourceOption? {
        val normalized = paths
            .filter(String::isNotBlank)
            .distinct()
        if (normalized.isEmpty()) {
            return null
        }

        return DeleteSourceOption(
            label = str(labelResId),
            paths = normalized
        )
    }

    private fun sourceDeleteOptions(vararg options: DeleteSourceOption?): List<DeleteSourceOption> =
        options.filterNotNull()

}
