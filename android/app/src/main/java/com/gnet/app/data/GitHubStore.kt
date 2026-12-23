package com.gnet.app.data

import android.content.Context
import org.json.JSONObject

/** Cache + last-fetch for Utilities -> GitHub: raw repo-list JSON
 *  per account for instant open, in app-private storage. */
object GitHubStore {
    private const val PREFS = "gnet_github"

    fun saveRepos(context: Context, accountId: String, json: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("repos_$accountId", json)
            .putLong("fetch_$accountId", System.currentTimeMillis())
            .apply()
    }

    fun loadRepos(context: Context, accountId: String): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("repos_$accountId", "") ?: ""

    fun lastFetch(context: Context, accountId: String): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("fetch_$accountId", 0L)

    fun saveExplore(context: Context, json: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("explore", json).apply()
    }

    fun loadExplore(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("explore", "") ?: ""

    /** Tiny JSON-object cache for arbitrary GET payloads. */
    fun put(context: Context, key: String, value: JSONObject) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("c_$key", value.toString()).apply()
    }
}
