package com.merjane.pdalocator

import android.content.Context
import android.content.SharedPreferences

object PdaConfig {
    private const val PREFS_NAME = "pda_locator_prefs"
    private const val KEY_PDA_ID = "pda_id"
    private const val DEFAULT_PDA_ID = 1

    fun getPdaId(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PDA_ID, DEFAULT_PDA_ID)
    }

    fun setPdaId(context: Context, pdaId: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PDA_ID, pdaId)
            .apply()
    }
}