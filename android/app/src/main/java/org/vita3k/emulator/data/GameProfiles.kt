package org.vita3k.emulator.data

import android.util.Log
import org.json.JSONObject
import org.vita3k.emulator.NativeLib
import java.io.File
import kotlin.math.roundToInt

/**
 * Per-game profiles: notes, known issues and recommended settings, kept as small JSON files in
 * `ux0/data/vita3r/profiles/<TITLE ID>.json`. They arrive with an ordinary extension zip (files/data/vita3r/profiles/...),
 * so the database can be updated without a new app version.
 *
 * ```
 * {
 *   "schema": 1,
 *   "title_id": "PCSE00000",
 *   "name": "Game name",
 *   "notes": ["free text"],
 *   "issues": [{"level": "info|warn|bug", "text": "what is wrong"}],
 *   "settings": {"resolution_multiplier": 1.0, "screen_filter": "FSR", "fsr_sharpness": 0.9},
 *   "tested": "Samsung S22+ (Adreno 730), Vita3R 1.5.1"
 * }
 * ```
 * Only the settings listed in [applySettings] are accepted; everything else in the file is ignored.
 */
object GameProfiles {
    private const val TAG = "GameProfiles"
    private const val MAX_FILE_BYTES = 64 * 1024L
    private const val MAX_ITEMS = 20
    private const val MAX_TEXT = 500

    private val TITLE_ID = Regex("[A-Z0-9]{9}")
    private val FILTERS = setOf("Nearest", "Bilinear", "Bicubic", "FXAA", "SMAA", "VSS", "FSR")
    private val ANISOTROPIC = setOf(1, 2, 4, 8, 16)

    class Issue(val level: String, val text: String)

    /** [settings] holds only validated values: Float, Int, Boolean or String, keyed by the JSON name. */
    class Profile(
        val titleId: String,
        val name: String,
        val notes: List<String>,
        val issues: List<Issue>,
        val settings: Map<String, Any>,
        val tested: String?
    )

    fun profilesDir(): File = File(NativeLib.getCurrentEmulatorPath().trimEnd('/'), "ux0/data/vita3r/profiles")

    /** Returns the profile of [titleId], or null when there is none or the file is not usable. */
    fun load(titleId: String): Profile? {
        if (!TITLE_ID.matches(titleId)) return null
        return try {
            val file = File(profilesDir(), "$titleId.json")
            if (!file.isFile || file.length() > MAX_FILE_BYTES) return null
            parse(titleId, file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            Log.w(TAG, "profile $titleId is not usable: $e")
            null
        }
    }

    internal fun parse(titleId: String, json: String): Profile? {
        val root = JSONObject(json)
        if (root.optInt("schema", 1) != 1) return null
        if (root.optString("title_id", titleId) != titleId) return null

        fun texts(key: String): List<String> {
            val array = root.optJSONArray(key) ?: return emptyList()
            val out = ArrayList<String>()
            for (i in 0 until minOf(array.length(), MAX_ITEMS)) {
                val text = array.optString(i, "").trim()
                if (text.isNotEmpty()) out.add(text.take(MAX_TEXT))
            }
            return out
        }

        val issues = ArrayList<Issue>()
        root.optJSONArray("issues")?.let { array ->
            for (i in 0 until minOf(array.length(), MAX_ITEMS)) {
                val item = array.optJSONObject(i) ?: continue
                val text = item.optString("text", "").trim()
                if (text.isEmpty()) continue
                val level = item.optString("level", "info").takeIf { it == "warn" || it == "bug" } ?: "info"
                issues.add(Issue(level, text.take(MAX_TEXT)))
            }
        }

        val settings = LinkedHashMap<String, Any>()
        root.optJSONObject("settings")?.let { raw ->
            if (raw.has("resolution_multiplier")) {
                val value = raw.optDouble("resolution_multiplier", Double.NaN)
                if (!value.isNaN()) settings["resolution_multiplier"] = ((value * 4).roundToInt().coerceIn(2, 32) / 4f)
            }
            if (raw.has("screen_filter")) {
                val value = raw.optString("screen_filter", "")
                if (value in FILTERS) settings["screen_filter"] = value
            }
            if (raw.has("fsr_sharpness")) {
                val value = raw.optDouble("fsr_sharpness", Double.NaN)
                if (!value.isNaN()) settings["fsr_sharpness"] = value.toFloat().coerceIn(0f, 1f)
            }
            if (raw.has("anisotropic_filtering")) {
                val value = raw.optInt("anisotropic_filtering", 0)
                if (value in ANISOTROPIC) settings["anisotropic_filtering"] = value
            }
            for (key in listOf("high_accuracy", "disable_surface_sync", "async_pipeline_compilation", "accurate_thread_scheduling")) {
                if (raw.has(key)) settings[key] = raw.optBoolean(key)
            }
        }

        val name = root.optString("name", "").trim().take(MAX_TEXT)
        val tested = root.optString("tested", "").trim().take(MAX_TEXT).ifEmpty { null }
        val profile = Profile(titleId, name, texts("notes"), issues, settings, tested)
        val empty = profile.notes.isEmpty() && profile.issues.isEmpty() && profile.settings.isEmpty()
        return if (empty) null else profile
    }

    /**
     * Writes the recommended settings into the custom config of [titleId] (the global settings stay as they are).
     * Returns the JSON names of the settings that were set; run it off the main thread.
     */
    fun applySettings(titleId: String, profile: Profile): List<String> {
        if (profile.settings.isEmpty()) return emptyList()
        val base = NativeLib.getCustomConfig(titleId) ?: NativeLib.getGlobalConfig() ?: return emptyList()
        val config = base.copy()
        val applied = ArrayList<String>()
        for ((key, value) in profile.settings) {
            when (key) {
                "resolution_multiplier" -> config.resolutionMultiplier = value as Float
                "screen_filter" -> config.screenFilter = value as String
                "fsr_sharpness" -> config.fsrSharpness = value as Float
                "anisotropic_filtering" -> config.anisotropicFiltering = value as Int
                "high_accuracy" -> config.highAccuracy = value as Boolean
                "disable_surface_sync" -> config.disableSurfaceSync = value as Boolean
                "async_pipeline_compilation" -> config.asyncPipelineCompilation = value as Boolean
                "accurate_thread_scheduling" -> config.accurateThreadScheduling = value as Boolean
                else -> continue
            }
            applied.add(key)
        }
        if (applied.isNotEmpty()) NativeLib.saveSettings(titleId, config)
        return applied
    }
}
