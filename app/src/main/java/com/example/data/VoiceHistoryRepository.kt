package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.voice.VoiceStepLog
import com.example.voice.VoiceTaskRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.voiceHistoryStore: DataStore<Preferences> by preferencesDataStore(name = "sayd_voice_history")

class VoiceHistoryRepository(private val context: Context) {

    private object Keys {
        val RECORDS_JSON = stringPreferencesKey("records_json")
    }

    val records: Flow<List<VoiceTaskRecord>> = context.voiceHistoryStore.data.map { prefs ->
        decode(prefs[Keys.RECORDS_JSON].orEmpty())
    }

    suspend fun addRecord(record: VoiceTaskRecord) {
        context.voiceHistoryStore.edit { prefs ->
            val current = decode(prefs[Keys.RECORDS_JSON].orEmpty())
            val updated = (listOf(record) + current).take(40)
            prefs[Keys.RECORDS_JSON] = encode(updated)
        }
    }

    suspend fun deleteRecord(id: String) {
        context.voiceHistoryStore.edit { prefs ->
            val updated = decode(prefs[Keys.RECORDS_JSON].orEmpty()).filterNot { it.id == id }
            prefs[Keys.RECORDS_JSON] = encode(updated)
        }
    }

    suspend fun clearAll() {
        context.voiceHistoryStore.edit { prefs ->
            prefs[Keys.RECORDS_JSON] = "[]"
        }
    }

    private fun encode(list: List<VoiceTaskRecord>): String {
        val arr = JSONArray()
        list.forEach { rec ->
            val obj = JSONObject()
            obj.put("id", rec.id)
            obj.put("command", rec.command)
            obj.put("succeeded", rec.succeeded)
            obj.put("summary", rec.summary)
            obj.put("fullAnswer", rec.fullAnswer)
            obj.put("usedAi", rec.usedAi)
            obj.put("durationMs", rec.durationMs)
            obj.put("createdAt", rec.createdAt)
            val stepsArr = JSONArray()
            rec.steps.forEach { s ->
                val so = JSONObject()
                so.put("stepNumber", s.stepNumber)
                so.put("actionLabel", s.actionLabel)
                so.put("detail", s.detail)
                so.put("usedAi", s.usedAi)
                so.put("timestamp", s.timestamp)
                stepsArr.put(so)
            }
            obj.put("steps", stepsArr)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun decode(raw: String): List<VoiceTaskRecord> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val stepsArr = obj.optJSONArray("steps") ?: JSONArray()
                    val steps = buildList {
                        for (j in 0 until stepsArr.length()) {
                            val so = stepsArr.getJSONObject(j)
                            add(
                                VoiceStepLog(
                                    stepNumber = so.optInt("stepNumber", j + 1),
                                    actionLabel = so.optString("actionLabel", ""),
                                    detail = so.optString("detail", ""),
                                    usedAi = so.optBoolean("usedAi", false),
                                    timestamp = so.optLong("timestamp", 0L)
                                )
                            )
                        }
                    }
                    add(
                        VoiceTaskRecord(
                            id = obj.optString("id"),
                            command = obj.optString("command"),
                            succeeded = obj.optBoolean("succeeded", false),
                            summary = obj.optString("summary", ""),
                            fullAnswer = obj.optString("fullAnswer", ""),
                            usedAi = obj.optBoolean("usedAi", false),
                            steps = steps,
                            durationMs = obj.optLong("durationMs", 0L),
                            createdAt = obj.optLong("createdAt", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
