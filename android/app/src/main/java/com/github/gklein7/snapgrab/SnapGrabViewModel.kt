package com.github.gklein7.snapgrab

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class MediaPreview(
    val title: String,
    val uploader: String,
    val thumbnail: String?,
    val qualityOptions: List<QualityOption>,
    val maxHeight: Int?,
)

data class SnapGrabUiState(
    val url: String = "",
    val preview: MediaPreview? = null,
    val mediaType: String = "video",
    val quality: String = "best",
    val isLookingUp: Boolean = false,
    val isStartingDownload: Boolean = false,
    val errorMessage: String? = null,
) {
    val qualityOptions: List<QualityOption>
        get() = preview?.qualityOptions ?: QualityOptions.defaults

    /** A preferência do usuário ([quality]) ajustada ao que este vídeo oferece. */
    val selectedQuality: String
        get() = QualityOptions.reconcile(quality, qualityOptions, preview?.maxHeight)
}

class SnapGrabViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = DownloadPreferences(application)

    var uiState by mutableStateOf(
        SnapGrabUiState(mediaType = preferences.mediaType, quality = preferences.quality),
    )
        private set

    private val _workInfo = MutableStateFlow<WorkInfo?>(null)
    val workInfo: StateFlow<WorkInfo?> = _workInfo.asStateFlow()
    private var observation: Job? = null

    fun updateUrl(value: String) {
        uiState = uiState.copy(url = value, preview = null, errorMessage = null)
    }

    fun setSharedText(value: String?) {
        val url = MediaUrl.extract(value)
        if (url == null) {
            uiState = uiState.copy(errorMessage = "Não encontrei um link HTTP ou HTTPS nesse conteúdo.")
            return
        }
        uiState = uiState.copy(url = url, preview = null, errorMessage = null)
    }

    fun setMediaType(value: String) {
        if (value == "video" || value == "audio") {
            preferences.mediaType = value
            uiState = uiState.copy(mediaType = value)
        }
    }

    fun selectQuality(value: String) {
        if (uiState.qualityOptions.any { it.value == value }) {
            preferences.quality = value
            uiState = uiState.copy(quality = value)
        }
    }

    fun lookup() {
        val url = MediaUrl.extract(uiState.url)
        if (url == null) {
            uiState = uiState.copy(errorMessage = "Digite um link HTTP ou HTTPS válido.")
            return
        }

        uiState = uiState.copy(
            url = url,
            preview = null,
            isLookingUp = true,
            errorMessage = null,
        )
        viewModelScope.launch {
            try {
                val json = withContext(Dispatchers.IO) {
                    val outputDir = File(getApplication<Application>().cacheDir, "preview")
                    Python.getInstance()
                        .getModule("snapgrab_android")
                        .callAttr(
                            "get_info_json",
                            url,
                            outputDir.absolutePath,
                            ffmpegPath(),
                        )
                        .toJava(String::class.java)
                }
                val response = JSONObject(json)
                val options = buildList {
                    val source = response.optJSONArray("quality_options")
                    if (source != null) {
                        for (index in 0 until source.length()) {
                            val option = source.optJSONObject(index) ?: continue
                            val value = option.optString("value")
                            if (value.isNotBlank()) {
                                add(QualityOption(value, option.optString("label", value)))
                            }
                        }
                    }
                    if (isEmpty()) add(QualityOption(QualityOptions.BEST, "Máx."))
                }
                val lookupError = response.optString("error").takeIf(String::isNotBlank)
                uiState = uiState.copy(
                    preview = if (lookupError != null) null else MediaPreview(
                        title = response.optString("title", url),
                        uploader = response.optString("uploader"),
                        thumbnail = response.optString("thumbnail").takeIf { it.isNotBlank() && it != "null" },
                        qualityOptions = options,
                        maxHeight = response.optJSONArray("available_resolutions")
                            ?.optInt(0)
                            ?.takeIf { it > 0 },
                    ),
                    isLookingUp = false,
                    errorMessage = lookupError,
                )
            } catch (error: Exception) {
                uiState = uiState.copy(
                    isLookingUp = false,
                    errorMessage = error.message ?: "Não foi possível carregar a prévia.",
                )
            }
        }
    }

    /** Retorna `true` quando o download entrou na fila. */
    fun startDownload(): Boolean {
        if (uiState.isStartingDownload || _workInfo.value?.state?.isFinished == false) return false
        val url = MediaUrl.extract(uiState.url)
        if (url == null) {
            uiState = uiState.copy(errorMessage = "Digite um link HTTP ou HTTPS válido.")
            return false
        }

        uiState = uiState.copy(url = url, isStartingDownload = true, errorMessage = null)
        _workInfo.value = null

        return try {
            val workId = DownloadWorker.enqueue(
                getApplication(),
                url = url,
                mediaType = uiState.mediaType,
                quality = uiState.selectedQuality,
                title = uiState.preview?.title,
            )
            val manager = WorkManager.getInstance(getApplication())
            observation?.cancel()
            observation = viewModelScope.launch {
                manager.getWorkInfoByIdFlow(workId).collect { info ->
                    _workInfo.value = info
                    if (info != null) uiState = uiState.copy(isStartingDownload = false)
                }
            }
            true
        } catch (error: Exception) {
            uiState = uiState.copy(
                isStartingDownload = false,
                errorMessage = error.message ?: "Não foi possível iniciar o download.",
            )
            false
        }
    }

    fun cancelDownload() {
        val workId = _workInfo.value?.id ?: return
        WorkManager.getInstance(getApplication()).cancelWorkById(workId)
    }

    private fun ffmpegPath(): String =
        File(getApplication<Application>().applicationInfo.nativeLibraryDir, "libffmpeg.so").absolutePath
}
