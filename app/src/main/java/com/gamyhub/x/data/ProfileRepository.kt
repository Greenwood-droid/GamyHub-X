package com.gamyhub.x.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class ProfileRepository(context: Context) {

    private val storageFile = File(context.filesDir, "profiles.json")
    private val profiles = mutableListOf<KeyProfile>()

    init {
        load()
    }

    @Synchronized
    fun getAll(): List<KeyProfile> = profiles.toList()

    @Synchronized
    fun getById(id: String?): KeyProfile? = profiles.firstOrNull { it.id == id }

    @Synchronized
    fun getByPackage(packageName: String): KeyProfile? =
        profiles.firstOrNull { it.packageName == packageName }

    @Synchronized
    fun upsert(profile: KeyProfile) {
        val index = profiles.indexOfFirst { it.id == profile.id }
        if (index >= 0) {
            profiles[index] = profile
        } else {
            profiles.add(profile)
        }
        save()
    }

    @Synchronized
    fun delete(profileId: String) {
        profiles.removeAll { it.id == profileId }
        save()
    }

    @Synchronized
    fun exportAllToJson(): String {
        val root = JSONObject()
        root.put("app", "GamyHub X")
        root.put("schemaVersion", 1)
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        root.put("profiles", arr)
        return root.toString(2)
    }

    @Synchronized
    fun exportProfileToJson(profile: KeyProfile): String = profile.toJson().toString(2)

    @Synchronized
    fun importFromJson(rawJson: String): Int {
        val trimmed = rawJson.trim()
        var imported = 0
        if (trimmed.startsWith("{")) {
            val obj = JSONObject(trimmed)
            val arr = obj.optJSONArray("profiles")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val pObj = arr.optJSONObject(i) ?: continue
                    val p = KeyProfile.fromJson(pObj)
                    upsertInternal(p)
                    imported++
                }
            } else {
                upsertInternal(KeyProfile.fromJson(obj))
                imported = 1
            }
        } else if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                val pObj = arr.optJSONObject(i) ?: continue
                upsertInternal(KeyProfile.fromJson(pObj))
                imported++
            }
        }
        if (imported > 0) save()
        return imported
    }

    private fun upsertInternal(profile: KeyProfile) {
        val index = profiles.indexOfFirst { it.id == profile.id }
        if (index >= 0) profiles[index] = profile else profiles.add(profile)
    }

    private fun load() {
        profiles.clear()
        if (!storageFile.exists()) return
        runCatching {
            val text = storageFile.readText(Charsets.UTF_8)
            val root = JSONObject(text)
            val arr = root.optJSONArray("profiles") ?: return
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                profiles.add(KeyProfile.fromJson(obj))
            }
        }
    }

    private fun save() {
        runCatching {
            storageFile.writeText(exportAllToJson(), Charsets.UTF_8)
        }
    }
}
