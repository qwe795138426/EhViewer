package com.hippo.ehviewer.widget

import android.content.SharedPreferences
import com.hippo.ehviewer.client.data.ListUrlBuilder
import org.json.JSONException
import org.json.JSONObject

// A preset is independent of the current search text, site, subscription and page cursor.
internal class FilterPresets(private val preferences: SharedPreferences) {
    fun save(name: String, filters: ListUrlBuilder): Boolean {
        if (name.isBlank() || preferences.contains(name) || !filters.hasFilters) return false
        val value = JSONObject()
            .put("category", filters.category)
            .put("flags", filters.advanceSearch)
            .put("rating", filters.minRating)
            .put("from", filters.pageFrom)
            .put("to", filters.pageTo)
        preferences.edit().putString(name, value.toString()).apply()
        return true
    }

    fun remove(name: String) = preferences.edit().remove(name).apply()

    fun entries(): List<Pair<String, ListUrlBuilder>> = preferences.all.mapNotNull { (name, value) ->
        if (value !is String) return@mapNotNull null
        try {
            val data = JSONObject(value)
            name to ListUrlBuilder(
                category = data.getInt("category"),
                advanceSearch = data.getInt("flags"),
                minRating = data.getInt("rating"),
                pageFrom = data.getInt("from"),
                pageTo = data.getInt("to"),
            )
        } catch (_: JSONException) {
            null
        }
    }.sortedBy { it.first }
}
