package com.lockmyfile.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class VaultProfile(val id: String, val name: String)

object VaultRegistry {
    private const val PREFS = "vault_registry"
    private const val KEY = "profiles"

    @Synchronized
    fun ensureDefault(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY)) {
            val name = context.getSharedPreferences("vault_config", Context.MODE_PRIVATE)
                .getString("vault_name", "خزنـتي") ?: "خزنـتي"
            val array = JSONArray().put(JSONObject().put("id", "default").put("name", name))
            prefs.edit().putString(KEY, array.toString()).putString("active_id", "default").commit()
        }
    }

    @Synchronized
    fun all(context: Context): List<VaultProfile> {
        ensureDefault(context)
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val array = JSONArray(raw)
        return (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            VaultProfile(item.getString("id"), item.getString("name"))
        }
    }

    fun activeId(context: Context): String {
        ensureDefault(context)
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("active_id", "default") ?: "default"
    }

    fun setActive(context: Context, id: String) {
        require(all(context).any { it.id == id })
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("active_id", id).commit())
    }

    @Synchronized
    fun create(context: Context, name: String): String {
        require(name.isNotBlank() && name.length <= 40)
        val profiles = all(context)
        require(profiles.none { it.name.equals(name.trim(), true) }) { "يوجد خزنة بهذا الاسم بالفعل." }
        val id = UUID.randomUUID().toString()
        save(context, profiles + VaultProfile(id, name.trim()))
        return id
    }

    @Synchronized
    fun rename(context: Context, id: String, name: String) {
        require(name.isNotBlank() && name.length <= 40)
        val profiles = all(context)
        require(profiles.none { it.id != id && it.name.equals(name.trim(), true) }) { "اسم الخزنة مستخدم بالفعل." }
        require(profiles.any { it.id == id })
        save(context, profiles.map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    @Synchronized
    fun delete(context: Context, id: String) {
        require(id != "default") { "لا يمكن حذف الخزنة الأساسية." }
        val profiles = all(context)
        require(profiles.size > 1)
        save(context, profiles.filterNot { it.id == id })
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString("active_id", "default") == id) prefs.edit().putString("active_id", "default").commit()
    }

    private fun save(context: Context, profiles: List<VaultProfile>) {
        val array = JSONArray()
        profiles.forEach { array.put(JSONObject().put("id", it.id).put("name", it.name)) }
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).commit())
    }
}
