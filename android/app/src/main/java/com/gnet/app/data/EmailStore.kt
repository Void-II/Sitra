package com.gnet.app.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Local cache + session state for Utilities -> Email.
 *
 * Cache: one JSON file per mail account under filesDir/email-cache,
 * holding the raw server payloads (labels, thread lists per
 * label/query, opened thread bodies) plus the last successful fetch
 * time, so reopening Email renders instantly and the last-fetch tag
 * ages from the real fetch. Opened threads are capped to the most
 * recent [MAX_CACHED_THREADS]. Mail bodies are the user's own mail
 * on their own device; the file lives in app-private storage.
 *
 * Session: last label/query/open thread and the in-progress compose
 * draft (text only — picked attachment URIs are not persisted) in
 * SharedPreferences, restored when the page reopens.
 */
object EmailStore {
    private const val PREFS = "gnet_email"
    private const val MAX_CACHED_THREADS = 30

    data class Session(
        val label: String = "Inbox",
        val query: String = "",
        val threadId: String = "",
        val threadSubject: String = "",
        /** Compose draft JSON (mode/to/cc/bcc/subject/body/ids). */
        val composeDraft: String = "",
    )

    fun loadSession(context: Context): Session {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Session(
            label = p.getString("label", "Inbox") ?: "Inbox",
            query = p.getString("query", "") ?: "",
            threadId = p.getString("threadId", "") ?: "",
            threadSubject = p.getString("threadSubject", "") ?: "",
            composeDraft = p.getString("composeDraft", "") ?: "",
        )
    }

    fun saveSession(context: Context, session: Session) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("label", session.label)
            .putString("query", session.query)
            .putString("threadId", session.threadId)
            .putString("threadSubject", session.threadSubject)
            .putString("composeDraft", session.composeDraft)
            .apply()
    }

    // ── Cache ────────────────────────────────────────────────────────

    private fun cacheFile(context: Context, accountId: String): File {
        val dir = File(context.filesDir, "email-cache").apply { mkdirs() }
        val safe = accountId.replace(Regex("[^A-Za-z0-9-]"), "_")
        return File(dir, "$safe.json")
    }

    private fun readCache(context: Context, accountId: String): JSONObject {
        val file = cacheFile(context, accountId)
        if (!file.exists()) return JSONObject()
        return runCatching { JSONObject(file.readText()) }
            .getOrDefault(JSONObject())
    }

    private fun writeCache(
        context: Context,
        accountId: String,
        cache: JSONObject,
    ) {
        runCatching {
            cacheFile(context, accountId).writeText(cache.toString())
        }
    }

    fun lastFetchAt(context: Context, accountId: String): Long =
        readCache(context, accountId).optLong("lastFetchAt", 0L)

    fun cachedLabels(context: Context, accountId: String): JSONObject? =
        readCache(context, accountId).optJSONObject("labels")

    fun saveLabels(
        context: Context,
        accountId: String,
        labelsResult: JSONObject,
    ) {
        val cache = readCache(context, accountId)
        cache.put("labels", labelsResult)
        cache.put("lastFetchAt", System.currentTimeMillis())
        writeCache(context, accountId, cache)
    }

    private fun listKey(label: String, query: String): String =
        if (query.isNotBlank()) "q:$query" else "l:$label"

    /** Cached raw `list` result for this label/query, or null. */
    fun cachedList(
        context: Context,
        accountId: String,
        label: String,
        query: String,
    ): JSONObject? = readCache(context, accountId)
        .optJSONObject("lists")
        ?.optJSONObject(listKey(label, query))
        ?.optJSONObject("result")

    fun saveList(
        context: Context,
        accountId: String,
        label: String,
        query: String,
        threadsResult: JSONObject,
    ) {
        val cache = readCache(context, accountId)
        val lists = cache.optJSONObject("lists") ?: JSONObject()
        lists.put(
            listKey(label, query),
            JSONObject()
                .put("fetchedAt", System.currentTimeMillis())
                .put("result", threadsResult),
        )
        cache.put("lists", lists)
        cache.put("lastFetchAt", System.currentTimeMillis())
        writeCache(context, accountId, cache)
    }

    /** Cached raw `thread` result, or null. */
    fun cachedThread(
        context: Context,
        accountId: String,
        threadId: String,
    ): JSONObject? = readCache(context, accountId)
        .optJSONObject("threads")
        ?.optJSONObject(threadId)
        ?.optJSONObject("result")

    fun saveThread(
        context: Context,
        accountId: String,
        threadResult: JSONObject,
    ) {
        val threadId = threadResult.optString("id")
        if (threadId.isBlank()) return
        val cache = readCache(context, accountId)
        val threads = cache.optJSONObject("threads") ?: JSONObject()
        threads.put(
            threadId,
            JSONObject()
                .put("fetchedAt", System.currentTimeMillis())
                .put("result", threadResult),
        )
        // Keep only the most recently fetched thread bodies.
        if (threads.length() > MAX_CACHED_THREADS) {
            val byAge = threads.keys().asSequence()
                .map { it to (threads.optJSONObject(it)
                    ?.optLong("fetchedAt", 0L) ?: 0L) }
                .sortedBy { it.second }
                .toList()
            byAge.take(threads.length() - MAX_CACHED_THREADS)
                .forEach { threads.remove(it.first) }
        }
        cache.put("threads", threads)
        cache.put("lastFetchAt", System.currentTimeMillis())
        writeCache(context, accountId, cache)
    }

    /** Drop one account's cache (account removed). */
    fun clearAccount(context: Context, accountId: String) {
        runCatching { cacheFile(context, accountId).delete() }
    }
}
