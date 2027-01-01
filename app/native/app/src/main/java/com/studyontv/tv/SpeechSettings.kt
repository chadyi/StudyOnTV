package com.studyontv.tv

import com.studyontv.runtime.RuntimeCloudSpeech
import org.json.JSONObject

/** 朗读配置读写与校验薄壳，规则校验由 `:runtime` 的 [RuntimeCloudSpeech] 承载。 */
internal object SpeechSettings {
    internal fun resolveChildReadingPrefs(childConfig: JSONObject, legacySpeech: JSONObject): Pair<Boolean, String> =
        RuntimeCloudSpeech.resolveChildReadingPrefs(childConfig, legacySpeech)

    internal fun extractChildReadingPatch(input: JSONObject): JSONObject =
        RuntimeCloudSpeech.extractChildReadingPatch(input)

    fun settings(store: LocalStore): JSONObject {
        val raw = try { JSONObject(store.get("speech_settings", "{}")) } catch (_: Exception) { JSONObject() }
        val childConfig = store.config()
        val gradingJson = store.get("grading_settings", "{}")
        return RuntimeCloudSpeech.formatPublicSettings(raw, childConfig, gradingJson)
    }

    fun save(store: LocalStore, input: JSONObject, onSaved: () -> Unit): JSONObject {
        val currentSpeech = try { JSONObject(store.get("speech_settings", "{}")) } catch (_: Exception) { JSONObject() }
        val currentGrading = try { JSONObject(store.get("grading_settings", "{}")) } catch (_: Exception) { JSONObject() }
        val prepared = RuntimeCloudSpeech.prepareSave(currentSpeech, currentGrading, input)
        store.set("speech_settings", prepared.nextSpeech.toString())
        if (prepared.childPatch.length() > 0) store.saveConfig(prepared.childPatch)
        if (prepared.syncedGrading != null) store.set("grading_settings", prepared.syncedGrading.toString())
        onSaved()
        return settings(store)
    }

    fun applySpeechKeyMutations(next: JSONObject, input: JSONObject) =
        RuntimeCloudSpeech.applySpeechKeyMutations(next, input)

    fun resolveDeepseekKey(config: JSONObject, gradingJsonProvider: () -> String): String =
        RuntimeCloudSpeech.resolveDeepseekKey(config, gradingJsonProvider)

    fun deepseekKey(config: JSONObject, store: LocalStore? = null): String =
        resolveDeepseekKey(config) { (store ?: DeviceRuntime.store).get("grading_settings", "{}") }

    fun resolveRecognizeKey(localOnly: Boolean, speechJson: String, gradingJsonProvider: () -> String): String =
        RuntimeCloudSpeech.resolveRecognizeKey(localOnly, speechJson, gradingJsonProvider)

    fun recognizeKey(store: LocalStore): String =
        resolveRecognizeKey(LocalOnlyGuard.enabled, store.get("speech_settings", "{}")) { store.get("grading_settings", "{}") }
}
