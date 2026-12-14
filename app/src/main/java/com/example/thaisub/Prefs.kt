package com.example.thaisub

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    const val KEY_API = "api_key"
    const val KEY_MODEL = "model"
    const val KEY_SRC = "src_lang"
    const val KEY_TGT = "tgt_lang"
    const val KEY_SIZE = "text_size"
    const val KEY_PACE = "pace"   // 0 빠름, 1 보통, 2 절약

    const val DEFAULT_MODEL = "gemini-3.1-flash-lite"
    const val DEFAULT_SRC = "태국어"
    const val DEFAULT_TGT = "한국어"
    const val DEFAULT_SIZE = 22
    const val DEFAULT_PACE = 1

    fun get(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
