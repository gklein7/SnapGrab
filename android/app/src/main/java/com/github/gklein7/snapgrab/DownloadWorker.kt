package com.github.gklein7.snapgrab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.chaquo.python.Python
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

class DownloadWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    private val notificationId = id.hashCode().and(Int.MAX_VALUE).coerceAtLeast(1)
    private val title = inputData.getString(KEY_TITLE)?.takeIf(String::isNotBlank) ?: "SnapGrab"

    /** Exigido pelo WorkManager para trabalho expresso antes do Android 12. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        createNotificationChannels()
        return ForegroundInfo(
            notificationId,
            buildNotification(null, "Preparando download…"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = inputData.getString(KEY_URL)
            ?: return@withContext Result.failure(
                workDataOf(KEY_ERROR to "O link do download está vazio."),
            )
        val mediaType = inputData.getString(KEY_MEDIA_TYPE) ?: "video"
        val quality = inputData.getString(KEY_QUALITY) ?: "best"
        val workDir = File(applicationContext.filesDir, "downloads/$id")

        try {
            if (!workDir.mkdirs() && !workDir.isDirectory) {
                return@withContext failure(url, "Não foi possível preparar o download.")
            }

            try {
                setForeground(getForegroundInfo())
            } catch (cancelled: CancellationException) {
                throw cancelled // Também é uma IllegalStateException.
            } catch (_: IllegalStateException) {
                // O Android 12+ pode negar o serviço se o popup já saiu da tela. O download
                // continua como trabalho comum, com a mesma notificação de progresso.
            }

            val ffmpegPath = File(applicationContext.applicationInfo.nativeLibraryDir, "libffmpeg.so")
            check(ffmpegPath.isFile) { "O FFmpeg não está disponível neste aparelho." }

            val callbacks = object : DownloadCallbacks {
                override fun isCancelled(): Boolean = isStopped

                override fun onProgress(percent: Int, status: String, speed: String, eta: String) {
                    // Depois do cancelamento, publicar de novo deixaria a notificação presa.
                    if (isStopped) return
                    val details = when (status) {
                        "downloading" -> listOf(speed, eta).filter(String::isNotBlank).joinToString(" · ")
                        "processing" -> "Preparando o arquivo…"
                        "cancelled" -> "Cancelando download…"
                        else -> "Baixando…"
                    }
                    setProgressAsync(workDataOf(
                        KEY_PERCENT to percent.coerceIn(0, 100),
                        KEY_STATUS to details,
                    ))
                    notify(notificationId, buildNotification(percent, details))
                }
            }

            val bridge = Python.getInstance().getModule("snapgrab_android")
            val response = bridge.callAttr(
                "download_json",
                url,
                workDir.absolutePath,
                ffmpegPath.absolutePath,
                mediaType,
                quality,
                callbacks,
            ).toJava(String::class.java)
            val result = JSONObject(response)

            if (isStopped || result.optBoolean("cancelled")) {
                return@withContext Result.failure(workDataOf(KEY_ERROR to "Download cancelado."))
            }
            if (!result.optBoolean("success")) {
                return@withContext failure(url, result.optString("error", "O download falhou."))
            }

            val output = File(result.getString("filename")).canonicalFile
            check(output.toPath().startsWith(workDir.canonicalFile.toPath())) {
                "O caminho do arquivo baixado não é válido."
            }
            check(output.isFile && output.length() > 0L) { "O arquivo final não foi encontrado." }

            setProgressAsync(workDataOf(KEY_PERCENT to 100, KEY_STATUS to "Salvando em Downloads…"))
            val publishedUri = publishToDownloads(output, mediaType)
            notifyCompleted(publishedUri, output.name)
            Result.success(workDataOf(KEY_URI to publishedUri.toString(), KEY_NAME to output.name))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure(url, error.message ?: "Ocorreu um erro durante o download.")
        } finally {
            workDir.deleteRecursively()
            NotificationManagerCompat.from(applicationContext).cancel(notificationId)
        }
    }

    private fun failure(url: String, message: String): Result {
        notifyFailed(url, message)
        return Result.failure(workDataOf(KEY_ERROR to message))
    }

    private fun createNotificationChannels() {
        applicationContext.getSystemService(NotificationManager::class.java)
            .createNotificationChannels(listOf(
                NotificationChannel(
                    CHANNEL_ID,
                    "Downloads do SnapGrab",
                    NotificationManager.IMPORTANCE_LOW,
                ),
                NotificationChannel(
                    RESULT_CHANNEL_ID,
                    "Downloads concluídos",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            ))
    }

    private fun notify(notificationId: Int, notification: Notification) {
        try {
            NotificationManagerCompat.from(applicationContext).notify(notificationId, notification)
        } catch (_: SecurityException) {
            // O usuário pode ter negado POST_NOTIFICATIONS. O download segue sem avisos.
        }
    }

    private fun notifyCompleted(uri: Uri, fileName: String) {
        val open = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, applicationContext.contentResolver.getType(uri))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        notifyResult(
            icon = android.R.drawable.stat_sys_download_done,
            resultTitle = "Download concluído",
            content = fileName,
            intent = open,
        )
    }

    private fun notifyFailed(url: String, message: String) {
        // Tocar reabre o popup com o mesmo link para tentar de novo.
        val retry = Intent(applicationContext, ShareActivity::class.java)
            .setAction(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, url)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        notifyResult(
            icon = android.R.drawable.stat_notify_error,
            resultTitle = "O download falhou. Toque para tentar de novo.",
            content = message,
            intent = retry,
        )
    }

    private fun notifyResult(icon: Int, resultTitle: String, content: String, intent: Intent) {
        createNotificationChannels()
        // Id próprio: o WorkManager remove a notificação de progresso ao encerrar o serviço.
        val resultId = notificationId xor 1
        notify(
            resultId,
            NotificationCompat.Builder(applicationContext, RESULT_CHANNEL_ID)
                .setSmallIcon(icon)
                .setContentTitle(resultTitle)
                .setContentText(content)
                .setStyle(NotificationCompat.BigTextStyle().bigText(content))
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(
                    applicationContext,
                    resultId,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ))
                .build(),
        )
    }

    private fun buildNotification(progress: Int?, content: String) =
        NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress?.coerceIn(0, 100) ?: 0, progress == null)
            .addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "Cancelar",
                    WorkManager.getInstance(applicationContext).createCancelPendingIntent(id),
                ).build(),
            )
            .build()

    private fun publishToDownloads(file: File, mediaType: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(
                MediaStore.MediaColumns.MIME_TYPE,
                if (mediaType == "audio") "audio/mpeg" else MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(file.extension.lowercase()) ?: "application/octet-stream",
            )
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/SnapGrab",
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = applicationContext.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Não foi possível criar o arquivo em Downloads/SnapGrab.")

        try {
            val destination = resolver.openOutputStream(uri, "w")
                ?: error("Não foi possível gravar o arquivo em Downloads/SnapGrab.")
            file.inputStream().use { input ->
                destination.use { output -> input.copyTo(output) }
            }
            val completed = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            check(resolver.update(uri, completed, null, null) == 1) {
                "Não foi possível concluir a gravação em Downloads/SnapGrab."
            }
            return uri
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    companion object {
        const val KEY_URL = "url"
        const val KEY_MEDIA_TYPE = "media_type"
        const val KEY_QUALITY = "quality"
        const val KEY_TITLE = "title"
        const val KEY_PERCENT = "percent"
        const val KEY_STATUS = "status"
        const val KEY_ERROR = "error"
        const val KEY_URI = "uri"
        const val KEY_NAME = "name"

        private const val CHANNEL_ID = "snapgrab-downloads"
        private const val RESULT_CHANNEL_ID = "snapgrab-results"

        fun enqueue(
            context: Context,
            url: String,
            mediaType: String,
            quality: String,
            title: String?,
        ): UUID {
            val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf(
                    KEY_URL to url,
                    KEY_MEDIA_TYPE to mediaType,
                    KEY_QUALITY to quality,
                    KEY_TITLE to title,
                ))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueue(request)
            return request.id
        }
    }
}
