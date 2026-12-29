package com.github.gklein7.snapgrab

import android.content.Context

/** Lembra o último formato e a última qualidade que o usuário escolheu. */
internal class DownloadPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("download", Context.MODE_PRIVATE)

    var mediaType: String
        get() = preferences.getString("media_type", null) ?: "video"
        set(value) = preferences.edit().putString("media_type", value).apply()

    var quality: String
        get() = preferences.getString("quality", null) ?: QualityOptions.BEST
        set(value) = preferences.edit().putString("quality", value).apply()
}
