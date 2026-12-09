package com.yue.browser.data.adblock

import android.content.Context
import java.io.File

/**
 * Reads line-based rule files, preferring the remotely-synced copy in
 * filesDir/adblock/rules/ and falling back to bundled assets.
 *
 * Remote rules are downloaded by FilterSyncEngine; asset copies are the
 * offline/default baseline shipped in the APK.
 */
object RuleFiles {
    private const val RULES_DIR = "adblock/rules"

    /**
     * @param ruleName file name inside rulesDir, e.g. "gambling_strict.txt"
     * @param assetPath asset fallback path, e.g. "filters/gambling_strict.txt"
     */
    fun lines(context: Context, ruleName: String, assetPath: String): List<String> {
        val remote = File(File(context.filesDir, RULES_DIR), ruleName)
        if (remote.exists()) {
            return try {
                remote.readLines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
            } catch (_: Exception) {
                emptyList()
            }
        }
        return readAssetLines(context, assetPath)
    }

    fun exists(context: Context, ruleName: String): Boolean {
        return File(File(context.filesDir, RULES_DIR), ruleName).exists()
    }

    private fun readAssetLines(context: Context, path: String): List<String> {
        return try {
            context.assets.open(path)
                .bufferedReader()
                .readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
