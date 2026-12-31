package com.yue.browser.data.repository

import com.yue.browser.domain.model.BrowserSettings
import com.yue.browser.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

import com.yue.browser.data.adblock.JudolReportQueue
import com.yue.browser.domain.model.SpeedDialConfig

class SettingsRepositoryImpl : SettingsRepository {
    companion object {
        val instance = SettingsRepositoryImpl()
        const val JUDOL_UNBLOCK_ALLOW_DURATION_MS = 30L * 24 * 60 * 60 * 1000
    }

    private var sharedPreferences: android.content.SharedPreferences? = null
    private var appContext: android.content.Context? = null
    private val _settings = MutableStateFlow(BrowserSettings())
    override val settingsFlow: StateFlow<BrowserSettings> = _settings.asStateFlow()

    fun initialize(context: android.content.Context) {
        appContext = context.applicationContext
        if (sharedPreferences != null) {
            loadSettings()
            return
        }
        sharedPreferences = context.getSharedPreferences("yue_browser_settings", android.content.Context.MODE_PRIVATE)
        loadSettings()
    }

    private fun isSystemDarkMode(): Boolean {
        val context = appContext ?: return false
        val uiMode = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        return uiMode == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    private fun loadSettings() {
        val prefs = sharedPreferences ?: return
        val context = appContext ?: return
        val defaultSettings = BrowserSettings()
        
        val savedDesktopDomains = prefs.getStringSet("desktopDomains", defaultSettings.desktopDomains) ?: defaultSettings.desktopDomains
        val desktopDomains = savedDesktopDomains.toMutableSet()
        val appLanguage = prefs.getString("appLanguage", "system") ?: "system"
        val appThemeMode = prefs.getString("appThemeMode", "system") ?: "system"
        val savedDrawerItems = prefs.getString("drawerItems", null)
            ?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }
            ?.takeIf { it.isNotEmpty() }
        val drawerItems = savedDrawerItems ?: defaultSettings.drawerItems
        val drawerGrid = prefs.getString("drawerGrid", null)
            ?.takeIf { it in listOf("5x2", "4x2", "4x3", "5x4") }
            ?: defaultSettings.drawerGrid
        val speedDialFillFrequent = prefs.getBoolean("speedDialFillFrequent", defaultSettings.speedDialFillFrequent)
        val speedDialShow = prefs.getBoolean("speedDialShow", defaultSettings.speedDialShow)
        val speedDialLimit = prefs.getInt("speedDialLimit", defaultSettings.speedDialLimit).coerceIn(0, 12)
        
        val systemDark = if (appThemeMode == "system") {
            val uiMode = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
            uiMode == android.content.res.Configuration.UI_MODE_NIGHT_YES
        } else {
            appThemeMode == "dark"
        }
        val isDark = prefs.getBoolean("isDarkModeSimulated", systemDark)
        val isJs = prefs.getBoolean("isJavaScriptEnabled", defaultSettings.isJavaScriptEnabled)
        val isUserScript = prefs.getBoolean("isUserScriptEnabled", defaultSettings.isUserScriptEnabled)
        val isZoom = prefs.getBoolean("isZoomEnabled", defaultSettings.isZoomEnabled)
        val isBgPlayNormal = prefs.getBoolean("isBackgroundPlayEnabledNormal", defaultSettings.isBackgroundPlayEnabledNormal)
        val isBgPlayPrivate = prefs.getBoolean("isBackgroundPlayEnabledPrivate", defaultSettings.isBackgroundPlayEnabledPrivate)
        val lockedDomains = prefs.getStringSet("lockedDomains", emptySet()) ?: emptySet()
        var webLockPinHash = prefs.getString("webLockPinHash", "") ?: ""
        // Migration: PIN length changed from 4 to 6, reset existing PIN
        val webLockPinMigrated = prefs.getBoolean("webLockPinMigrated", false)
        if (!webLockPinMigrated && webLockPinHash.isNotBlank()) {
            webLockPinHash = ""
            prefs.edit().putBoolean("webLockPinMigrated", true).apply()
        }
        val webLockAutoLockTimeout = prefs.getString("webLockAutoLockTimeout", "0") ?: "0"
        val webLockMaxAttempts = prefs.getInt("webLockMaxAttempts", defaultSettings.webLockMaxAttempts)
        val webLockLockDurationMinutes = prefs.getInt("webLockLockDurationMinutes", defaultSettings.webLockLockDurationMinutes)
        val webLockAttemptsEnabled = prefs.getBoolean("webLockAttemptsEnabled", defaultSettings.webLockAttemptsEnabled)
        val isVideoSpeedup = prefs.getBoolean("isVideoSpeedupEnabled", defaultSettings.isVideoSpeedupEnabled)
        val videoSpeedupRate = prefs.getFloat("videoSpeedupRate", defaultSettings.videoSpeedupRate)
        val isAutoPip = prefs.getBoolean("isAutoPipEnabled", defaultSettings.isAutoPipEnabled)
        val isVideoOrientationLocked = prefs.getBoolean("isVideoOrientationLocked", defaultSettings.isVideoOrientationLocked)
        val videoLockedOrientation = prefs.getInt("videoLockedOrientation", defaultSettings.videoLockedOrientation)
        val searchUrl = prefs.getString("searchEngineUrl", defaultSettings.searchEngineUrl) ?: defaultSettings.searchEngineUrl
        val isDownloadMultiThread = prefs.getBoolean("isDownloadMultiThread", defaultSettings.isDownloadMultiThread)
        val downloadDirectory = prefs.getString("downloadDirectory", defaultSettings.downloadDirectory) ?: defaultSettings.downloadDirectory
        val isDeletePhysicalFile = prefs.getBoolean("isDeletePhysicalFile", defaultSettings.isDeletePhysicalFile)
        val defaultConnectionCount = prefs.getInt("defaultConnectionCount", defaultSettings.defaultConnectionCount)
        val firstRunCompleted = prefs.getBoolean("firstRunCompleted", defaultSettings.firstRunCompleted)
        val isAdBlock = true // FORCED ON for testing
        val enabledAddons = prefs.getStringSet("enabledAddons", defaultSettings.enabledAddons) ?: defaultSettings.enabledAddons
        
        val isHttpsOnlyMode = prefs.getBoolean("isHttpsOnlyModeEnabled", defaultSettings.isHttpsOnlyModeEnabled)
        val isDoNotTrack = prefs.getBoolean("isDoNotTrackEnabled", defaultSettings.isDoNotTrackEnabled)
        val isBlockThirdPartyCookies = prefs.getBoolean("isBlockThirdPartyCookiesEnabled", defaultSettings.isBlockThirdPartyCookiesEnabled)
        val isFingerprintProtection = prefs.getBoolean("isFingerprintProtectionEnabled", defaultSettings.isFingerprintProtectionEnabled)
        val isReferrerControl = prefs.getBoolean("isReferrerControlEnabled", defaultSettings.isReferrerControlEnabled)
        val isSafeBrowsing = prefs.getBoolean("isSafeBrowsingEnabled", defaultSettings.isSafeBrowsingEnabled)
        val isBlockExternalAppRedirects = prefs.getBoolean("isBlockExternalAppRedirectsEnabled", defaultSettings.isBlockExternalAppRedirectsEnabled)
        val sitePermissionsJson = prefs.getString("sitePermissions", "{}") ?: "{}"
        val sitePermissions = try {
            val jsonObject = org.json.JSONObject(sitePermissionsJson)
            val map = mutableMapOf<String, Map<String, Boolean>>()
            val keys = jsonObject.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val innerObj = jsonObject.getJSONObject(key)
                val innerMap = mutableMapOf<String, Boolean>()
                val innerKeys = innerObj.keys()
                while (innerKeys.hasNext()) {
                    val innerKey = innerKeys.next()
                    innerMap[innerKey] = innerObj.getBoolean(innerKey)
                }
                map[key] = innerMap
            }
            map
        } catch (e: Exception) {
            emptyMap<String, Map<String, Boolean>>()
        }
        
        val savedAdblockWhitelist = prefs.getStringSet("adblockWhitelistedDomains", emptySet()) ?: emptySet()
        val savedDarkmodeWhitelist = prefs.getStringSet("darkmodeWhitelistedDomains", emptySet()) ?: emptySet()
        
        val filtersJson = prefs.getString("customAdBlockFilters", "[]") ?: "[]"
        val customFilters = try {
            val jsonArray = org.json.JSONArray(filtersJson)
            val list = mutableListOf<String>()
            for (i in 0 until jsonArray.length()) {
                list.add(jsonArray.getString(i))
            }
            list
        } catch (e: Exception) {
            emptyList<String>()
        }

        val isJudolContentScan = prefs.getBoolean("isJudolContentScanEnabled", defaultSettings.isJudolContentScanEnabled)
        val judolReportSharing = prefs.getBoolean("judolReportSharingEnabled", defaultSettings.judolReportSharingEnabled)
        val isJudolAutoBlock = prefs.getBoolean("isJudolAutoBlockEnabled", defaultSettings.isJudolAutoBlockEnabled)
        val judolAllowedJson = prefs.getString("judolAllowedHosts", "{}") ?: "{}"
        val judolAllowedHosts = try {
            val obj = org.json.JSONObject(judolAllowedJson)
            val now = System.currentTimeMillis()
            val map = mutableMapOf<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val host = keys.next()
                val expiry = obj.getLong(host)
                if (expiry > now) map[host] = expiry
            }
            map
        } catch (e: Exception) {
            emptyMap<String, Long>()
        }

        val speedDialsJson = prefs.getString("speedDials", "") ?: ""
        val speedDials = if (speedDialsJson.isBlank()) {
            defaultSettings.speedDials
        } else {
            try {
                val jsonArray = org.json.JSONArray(speedDialsJson)
                val list = mutableListOf<SpeedDialConfig>()
                for (i in 0 until jsonArray.length()) {
                    val obj = jsonArray.getJSONObject(i)
                    list.add(
                        SpeedDialConfig(
                            name = obj.getString("name"),
                            url = obj.getString("url"),
                            iconLetter = obj.getString("iconLetter"),
                            iconBgColorHex = obj.getString("iconBgColorHex")
                        )
                    )
                }
                list
            } catch (e: Exception) {
                defaultSettings.speedDials
            }
        }

        val addonsMetadataJson = prefs.getString("addonsMetadata", "{}") ?: "{}"
        val addonsMetadata = try {
            val jsonObject = org.json.JSONObject(addonsMetadataJson)
            val map = mutableMapOf<String, Map<String, String>>()
            val keys = jsonObject.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val innerObj = jsonObject.getJSONObject(key)
                val innerMap = mutableMapOf<String, String>()
                val innerKeys = innerObj.keys()
                while (innerKeys.hasNext()) {
                    val innerKey = innerKeys.next()
                    innerMap[innerKey] = innerObj.getString(innerKey)
                }
                map[key] = innerMap
            }
            map
        } catch (e: Exception) {
            emptyMap<String, Map<String, String>>()
        }

        val blockedSelectorsJson = prefs.getString("blockedCssSelectors", "{}") ?: "{}"
        val blockedSelectors = try {
            val jsonObject = org.json.JSONObject(blockedSelectorsJson)
            val map = mutableMapOf<String, List<String>>()
            val keys = jsonObject.keys()
            while (keys.hasNext()) {
                val domain = keys.next()
                val arr = jsonObject.getJSONArray(domain)
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) list.add(arr.getString(i))
                map[domain] = list
            }
            map
        } catch (e: Exception) {
            emptyMap<String, List<String>>()
        }

        _settings.value = BrowserSettings(
            desktopDomains = desktopDomains,
            isDarkModeSimulated = isDark,
            isJavaScriptEnabled = isJs,
            searchEngineUrl = searchUrl,
            isAdBlockEnabled = isAdBlock,
            enabledAddons = enabledAddons,
            isUserScriptEnabled = isUserScript,
            customAdBlockFilters = customFilters,
            isJudolContentScanEnabled = isJudolContentScan,
            judolReportSharingEnabled = judolReportSharing,
            isJudolAutoBlockEnabled = isJudolAutoBlock,
            judolAllowedHosts = judolAllowedHosts,
            speedDials = speedDials,
            addonsMetadata = addonsMetadata,
            blockedCssSelectors = blockedSelectors,
            privateBlockedCssDomains = prefs.getStringSet("privateBlockedCssDomains", emptySet()) ?: emptySet(),
            isZoomEnabled = isZoom,
            isBackgroundPlayEnabledNormal = isBgPlayNormal,
            isBackgroundPlayEnabledPrivate = isBgPlayPrivate,
            lockedDomains = lockedDomains,
            webLockPinHash = webLockPinHash,
            webLockAutoLockTimeout = webLockAutoLockTimeout,
            webLockMaxAttempts = webLockMaxAttempts,
            webLockLockDurationMinutes = webLockLockDurationMinutes,
            webLockAttemptsEnabled = webLockAttemptsEnabled,
            isVideoSpeedupEnabled = isVideoSpeedup,
            videoSpeedupRate = videoSpeedupRate,
            isAutoPipEnabled = isAutoPip,
            isVideoOrientationLocked = isVideoOrientationLocked,
            videoLockedOrientation = videoLockedOrientation,
            adblockWhitelistedDomains = savedAdblockWhitelist,
            darkmodeWhitelistedDomains = savedDarkmodeWhitelist,
            isDownloadMultiThread = isDownloadMultiThread,
            downloadDirectory = downloadDirectory,
            isDeletePhysicalFile = isDeletePhysicalFile,
            defaultConnectionCount = defaultConnectionCount,
            appLanguage = appLanguage,
            appThemeMode = appThemeMode,
            drawerItems = drawerItems,
            drawerGrid = drawerGrid,
            speedDialShow = speedDialShow,
            speedDialFillFrequent = speedDialFillFrequent,
            speedDialLimit = speedDialLimit,
            firstRunCompleted = firstRunCompleted,
            isHttpsOnlyModeEnabled = isHttpsOnlyMode,
            isDoNotTrackEnabled = isDoNotTrack,
            isBlockThirdPartyCookiesEnabled = isBlockThirdPartyCookies,
            isFingerprintProtectionEnabled = isFingerprintProtection,
            isReferrerControlEnabled = isReferrerControl,
            isSafeBrowsingEnabled = isSafeBrowsing,
            isBlockExternalAppRedirectsEnabled = isBlockExternalAppRedirects,
            sitePermissions = sitePermissions
        )
    }

    private fun saveSettings() {
        val prefs = sharedPreferences ?: return
        val current = _settings.value
        
        val filtersArray = org.json.JSONArray()
        current.customAdBlockFilters.forEach { filtersArray.put(it) }

        val judolAllowedObj = org.json.JSONObject()
        val judolNow = System.currentTimeMillis()
        current.judolAllowedHosts.forEach { (host, expiry) ->
            if (expiry > judolNow) judolAllowedObj.put(host, expiry)
        }
        
        val speedDialsArray = org.json.JSONArray()
        current.speedDials.forEach { dial ->
            val obj = org.json.JSONObject()
            obj.put("name", dial.name)
            obj.put("url", dial.url)
            obj.put("iconLetter", dial.iconLetter)
            obj.put("iconBgColorHex", dial.iconBgColorHex)
            speedDialsArray.put(obj)
        }

        val addonsMetadataObj = org.json.JSONObject()
        current.addonsMetadata.forEach { (addonId, map) ->
            val innerObj = org.json.JSONObject()
            map.forEach { (k, v) -> innerObj.put(k, v) }
            addonsMetadataObj.put(addonId, innerObj)
        }

        val blockedSelectorsObj = org.json.JSONObject()
        current.blockedCssSelectors.forEach { (domain, selectors) ->
            val arr = org.json.JSONArray()
            selectors.forEach { arr.put(it) }
            blockedSelectorsObj.put(domain, arr)
        }

        prefs.edit().apply {
            putStringSet("desktopDomains", current.desktopDomains)
            putString("drawerItems", current.drawerItems.joinToString(","))
            putString("drawerGrid", current.drawerGrid)
            putBoolean("speedDialFillFrequent", current.speedDialFillFrequent)
            putBoolean("speedDialShow", current.speedDialShow)
            putInt("speedDialLimit", current.speedDialLimit)
            putBoolean("isDarkModeSimulated", current.isDarkModeSimulated)
            putBoolean("isJavaScriptEnabled", current.isJavaScriptEnabled)
            putBoolean("isUserScriptEnabled", current.isUserScriptEnabled)
            putString("searchEngineUrl", current.searchEngineUrl)
            putBoolean("isAdBlockEnabled", current.isAdBlockEnabled)
            putStringSet("enabledAddons", current.enabledAddons)
            putString("customAdBlockFilters", filtersArray.toString())
            putBoolean("isJudolContentScanEnabled", current.isJudolContentScanEnabled)
            putBoolean("judolReportSharingEnabled", current.judolReportSharingEnabled)
            putBoolean("isJudolAutoBlockEnabled", current.isJudolAutoBlockEnabled)
            putString("judolAllowedHosts", judolAllowedObj.toString())
            putString("speedDials", speedDialsArray.toString())
            putString("addonsMetadata", addonsMetadataObj.toString())
            putString("blockedCssSelectors", blockedSelectorsObj.toString())
            putStringSet("privateBlockedCssDomains", current.privateBlockedCssDomains)
            putBoolean("isZoomEnabled", current.isZoomEnabled)
            putBoolean("isBackgroundPlayEnabledNormal", current.isBackgroundPlayEnabledNormal)
            putBoolean("isBackgroundPlayEnabledPrivate", current.isBackgroundPlayEnabledPrivate)
            putStringSet("lockedDomains", current.lockedDomains)
            putString("webLockPinHash", current.webLockPinHash)
            putString("webLockAutoLockTimeout", current.webLockAutoLockTimeout)
            putInt("webLockMaxAttempts", current.webLockMaxAttempts)
            putInt("webLockLockDurationMinutes", current.webLockLockDurationMinutes)
            putBoolean("webLockAttemptsEnabled", current.webLockAttemptsEnabled)
            putBoolean("isVideoSpeedupEnabled", current.isVideoSpeedupEnabled)
            putFloat("videoSpeedupRate", current.videoSpeedupRate)
            putBoolean("isAutoPipEnabled", current.isAutoPipEnabled)
            putBoolean("isVideoOrientationLocked", current.isVideoOrientationLocked)
            putInt("videoLockedOrientation", current.videoLockedOrientation)
            putStringSet("adblockWhitelistedDomains", current.adblockWhitelistedDomains)
            putStringSet("darkmodeWhitelistedDomains", current.darkmodeWhitelistedDomains)
            putBoolean("isDownloadMultiThread", current.isDownloadMultiThread)
            putString("downloadDirectory", current.downloadDirectory)
            putBoolean("isDeletePhysicalFile", current.isDeletePhysicalFile)
            putInt("defaultConnectionCount", current.defaultConnectionCount)
            putString("appLanguage", current.appLanguage)
            putString("appThemeMode", current.appThemeMode)
            putBoolean("firstRunCompleted", current.firstRunCompleted)
            
            putBoolean("isHttpsOnlyModeEnabled", current.isHttpsOnlyModeEnabled)
            putBoolean("isDoNotTrackEnabled", current.isDoNotTrackEnabled)
            putBoolean("isBlockThirdPartyCookiesEnabled", current.isBlockThirdPartyCookiesEnabled)
            putBoolean("isFingerprintProtectionEnabled", current.isFingerprintProtectionEnabled)
            putBoolean("isReferrerControlEnabled", current.isReferrerControlEnabled)
            putBoolean("isSafeBrowsingEnabled", current.isSafeBrowsingEnabled)
            putBoolean("isBlockExternalAppRedirectsEnabled", current.isBlockExternalAppRedirectsEnabled)
            
            val sitePermissionsObj = org.json.JSONObject()
            current.sitePermissions.forEach { (domain, map) ->
                val innerObj = org.json.JSONObject()
                map.forEach { (k, v) -> innerObj.put(k, v) }
                sitePermissionsObj.put(domain, innerObj)
            }
            putString("sitePermissions", sitePermissionsObj.toString())
            apply()
        }
    }

    override fun setDesktopSite(domain: String, enabled: Boolean) {
        val currentDomains = _settings.value.desktopDomains.toMutableSet()
        if (enabled) currentDomains.add(domain) else currentDomains.remove(domain)
        _settings.value = _settings.value.copy(desktopDomains = currentDomains)
        saveSettings()
    }

    override fun setDarkMode(enabled: Boolean) {
        _settings.value = _settings.value.copy(isDarkModeSimulated = enabled)
        saveSettings()
    }

    override fun setJavaScriptEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isJavaScriptEnabled = enabled)
        saveSettings()
    }

    override fun setUserScriptEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isUserScriptEnabled = enabled)
        saveSettings()
    }

    override fun setSearchEngineUrl(url: String) {
        _settings.value = _settings.value.copy(searchEngineUrl = url)
        saveSettings()
    }

    override fun setAdBlockEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isAdBlockEnabled = enabled)
        saveSettings()
    }

    override fun setAddonEnabled(addonId: String, enabled: Boolean) {
        val current = _settings.value.enabledAddons.toMutableSet()
        if (enabled) {
            current.add(addonId)
        } else {
            current.remove(addonId)
        }
        _settings.value = _settings.value.copy(enabledAddons = current)
        saveSettings()
    }

    override fun saveAddonMetadata(addonId: String, name: String, version: String, author: String, description: String) {
        val currentMetadata = _settings.value.addonsMetadata.toMutableMap()
        currentMetadata[addonId] = mapOf(
            "name" to name,
            "version" to version,
            "author" to author,
            "description" to description
        )
        _settings.value = _settings.value.copy(addonsMetadata = currentMetadata)
        saveSettings()
    }

    override fun addCustomAdBlockFilter(filter: String) {
        val trimmed = filter.trim()
        if (trimmed.isNotBlank() && !trimmed.contains(" ") && !_settings.value.customAdBlockFilters.contains(trimmed)) {
            _settings.value = _settings.value.copy(
                customAdBlockFilters = _settings.value.customAdBlockFilters + trimmed
            )
            saveSettings()
        }
    }

    override fun removeCustomAdBlockFilter(filter: String) {
        _settings.value = _settings.value.copy(
            customAdBlockFilters = _settings.value.customAdBlockFilters - filter
        )
        saveSettings()
        // Unblocking a domain cancels its still-queued judol report.
        appContext?.let { ctx ->
            runCatching {
                JudolReportQueue(ctx).removeByHost(
                    filter.trim().lowercase().removePrefix("www.").removePrefix("m."),
                )
            }
        }
        // Manual unblock is an explicit user decision: remember it like
        // "Allow" on the prompt so auto-block/prompt do not immediately
        // re-block the same host on the next visit.
        recordJudolAllowedHost(
            filter,
            System.currentTimeMillis() + JUDOL_UNBLOCK_ALLOW_DURATION_MS,
        )
    }

    override fun setJudolContentScanEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isJudolContentScanEnabled = enabled)
        saveSettings()
    }

    override fun setJudolReportSharingEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(judolReportSharingEnabled = enabled)
        saveSettings()
    }

    override fun setJudolAutoBlockEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isJudolAutoBlockEnabled = enabled)
        saveSettings()
    }

    override fun recordJudolAllowedHost(host: String, expiresAtMillis: Long) {
        val cleanHost = host.trim().lowercase().removePrefix("www.").removePrefix("m.")
        if (cleanHost.isBlank()) return
        val current = _settings.value.judolAllowedHosts.toMutableMap()
        current[cleanHost] = expiresAtMillis
        _settings.value = _settings.value.copy(judolAllowedHosts = current)
        saveSettings()
    }

    override fun removeJudolAllowedHost(host: String) {
        val cleanHost = host.trim().lowercase().removePrefix("www.").removePrefix("m.")
        val current = _settings.value.judolAllowedHosts.toMutableMap()
        if (current.remove(cleanHost) != null) {
            _settings.value = _settings.value.copy(judolAllowedHosts = current)
            saveSettings()
        }
    }

    override fun addBlockedCssSelector(host: String, selector: String) {
        val cleanDomain = host.removePrefix("www.").trim()
        val current = _settings.value.blockedCssSelectors.toMutableMap()
        val existing = current.remove(cleanDomain)?.toMutableList() ?: mutableListOf()
        if (!existing.contains(selector)) {
            existing.add(selector)
        }
        // Re-insert to move domain to the end so it becomes the most recently updated.
        current[cleanDomain] = existing
        _settings.value = _settings.value.copy(blockedCssSelectors = current)
        saveSettings()
    }

    override fun removeBlockedCssSelector(host: String, selector: String) {
        val cleanDomain = host.removePrefix("www.").trim()
        val current = _settings.value.blockedCssSelectors.toMutableMap()
        val existing = current[cleanDomain]?.toMutableList() ?: return
        existing.remove(selector)
        if (existing.isEmpty()) current.remove(cleanDomain) else current[cleanDomain] = existing
        // Domain tanpa selector tersisa tidak perlu ditandai privat lagi
        val privateDomains = if (cleanDomain in _settings.value.privateBlockedCssDomains && existing.isEmpty()) {
            _settings.value.privateBlockedCssDomains - cleanDomain
        } else _settings.value.privateBlockedCssDomains
        _settings.value = _settings.value.copy(blockedCssSelectors = current, privateBlockedCssDomains = privateDomains)
        saveSettings()
    }

    override fun markPrivateBlockedCssDomain(host: String) {
        val cleanDomain = host.removePrefix("www.").trim()
        if (cleanDomain.isBlank() || cleanDomain in _settings.value.privateBlockedCssDomains) return
        _settings.value = _settings.value.copy(
            privateBlockedCssDomains = _settings.value.privateBlockedCssDomains + cleanDomain
        )
        saveSettings()
    }

    override fun getBlockedCssSelectors(host: String): Set<String> {
        val cleanDomain = host.removePrefix("www.").trim()
        return _settings.value.blockedCssSelectors[cleanDomain]?.toSet() ?: emptySet()
    }

    override fun addSpeedDial(name: String, url: String) {
        val trimmedName = name.trim()
        var trimmedUrl = url.trim()
        if (trimmedName.isNotBlank() && trimmedUrl.isNotBlank()) {
            if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
                trimmedUrl = "https://$trimmedUrl"
            }
            val firstLetter = if (trimmedName.isNotEmpty()) trimmedName.take(1).uppercase() else "Y"
            val palette = listOf("4285F4", "34A853", "FBBC05", "EA4335", "9C27B0", "3F51B5", "00BCD4", "E91E63")
            val color = palette[Math.abs(trimmedUrl.hashCode()) % palette.size]

            // Maks 12 shortcut milik user (feedback user 2026-11-07)
            if (!_settings.value.speedDials.any { it.url == trimmedUrl } && _settings.value.speedDials.size < 12) {
                _settings.value = _settings.value.copy(
                    speedDials = _settings.value.speedDials + SpeedDialConfig(trimmedName, trimmedUrl, firstLetter, color)
                )
                saveSettings()
            }
        }
    }

    override fun removeSpeedDial(url: String) {
        _settings.value = _settings.value.copy(
            speedDials = _settings.value.speedDials.filter { it.url != url }
        )
        saveSettings()
    }

    override fun clearBrowserData(context: android.content.Context, cookies: Boolean, cache: Boolean) {
        if (cookies) {
            val cookieManager = android.webkit.CookieManager.getInstance()
            cookieManager.removeAllCookies {
                cookieManager.flush()
            }
        }
        if (cache) {
            try {
                context.cacheDir.deleteRecursively()
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    override fun setZoomEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isZoomEnabled = enabled)
        saveSettings()
    }

    override fun setBackgroundPlayEnabledNormal(enabled: Boolean) {
        _settings.value = _settings.value.copy(isBackgroundPlayEnabledNormal = enabled)
        saveSettings()
    }

    override fun setBackgroundPlayEnabledPrivate(enabled: Boolean) {
        _settings.value = _settings.value.copy(isBackgroundPlayEnabledPrivate = enabled)
        saveSettings()
    }

    // ====== Web Lock ======

    private fun sha256(input: String): String {
        val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    override fun addLockedDomain(domain: String) {
        var cleaned = domain.trim().lowercase()
        // Parse as URL to strip protocol/path/query if present
        try {
            val uri = android.net.Uri.parse(cleaned)
            if (uri.scheme != null || uri.host != null) {
                val host = uri.host ?: cleaned
                cleaned = host
            }
        } catch (_: Exception) { }
        cleaned = cleaned.removePrefix("www.").trimEnd('/')
        if (cleaned.isBlank()) return
        val current = _settings.value.lockedDomains.toMutableSet()
        current.add(cleaned)
        _settings.value = _settings.value.copy(lockedDomains = current)
        saveSettings()
    }

    override fun removeLockedDomain(domain: String) {
        var cleaned = domain.trim().lowercase()
        try {
            val uri = android.net.Uri.parse(cleaned)
            if (uri.scheme != null || uri.host != null) {
                val host = uri.host ?: cleaned
                cleaned = host
            }
        } catch (_: Exception) { }
        cleaned = cleaned.removePrefix("www.").trimEnd('/')
        val current = _settings.value.lockedDomains.toMutableSet()
        current.remove(cleaned)
        _settings.value = _settings.value.copy(lockedDomains = current)
        saveSettings()
    }

    override fun setWebLockPin(pin: String) {
        val hash = sha256(pin)
        _settings.value = _settings.value.copy(webLockPinHash = hash)
        saveSettings()
    }

    override fun clearWebLockPin() {
        _settings.value = _settings.value.copy(webLockPinHash = "")
        saveSettings()
    }

    override fun verifyWebLockPin(pin: String): Boolean {
        val stored = _settings.value.webLockPinHash
        if (stored.isBlank()) return false
        return sha256(pin) == stored
    }

    override fun isWebLockPinSet(): Boolean {
        return _settings.value.webLockPinHash.isNotBlank()
    }

    override fun setWebLockAutoLockTimeout(timeoutMinutes: String) {
        _settings.value = _settings.value.copy(webLockAutoLockTimeout = timeoutMinutes)
        saveSettings()
    }

    override fun setWebLockMaxAttempts(attempts: Int) {
        _settings.value = _settings.value.copy(webLockMaxAttempts = attempts.coerceIn(1, 20))
        saveSettings()
    }

    override fun setWebLockLockDurationMinutes(minutes: Int) {
        _settings.value = _settings.value.copy(webLockLockDurationMinutes = minutes.coerceIn(1, 60))
        saveSettings()
    }

    override fun setWebLockAttemptsEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(webLockAttemptsEnabled = enabled)
        saveSettings()
    }

    override fun setVideoSpeedupEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isVideoSpeedupEnabled = enabled)
        saveSettings()
    }

    override fun setVideoSpeedupRate(rate: Float) {
        _settings.value = _settings.value.copy(videoSpeedupRate = rate)
        saveSettings()
    }

    override fun setAutoPipEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isAutoPipEnabled = enabled)
        saveSettings()
    }

    override fun setVideoOrientationLocked(enabled: Boolean, orientation: Int) {
        _settings.value = _settings.value.copy(
            isVideoOrientationLocked = enabled,
            videoLockedOrientation = if (orientation != 0) orientation else _settings.value.videoLockedOrientation
        )
        saveSettings()
    }

    private fun getBaseDomain(domain: String): String {
        val clean = domain.removePrefix("www.").removePrefix("m.").trim().lowercase()
        val parts = clean.split(".")
        if (parts.size <= 2) return clean
        
        val last = parts.last()
        val secondLast = parts[parts.size - 2]
        
        val isDoubleTld = (last.length == 2 && secondLast.length <= 3) || 
                          (last.length == 3 && secondLast == "co") ||
                          (last.length == 2 && secondLast == "com")
                          
        return if (isDoubleTld && parts.size >= 3) {
            parts.subList(parts.size - 3, parts.size).joinToString(".")
        } else {
            parts.subList(parts.size - 2, parts.size).joinToString(".")
        }
    }

    override fun addAdblockWhitelistedDomain(domain: String) {
        val baseDomain = getBaseDomain(domain)
        val current = _settings.value.adblockWhitelistedDomains.toMutableSet()
        if (current.add(baseDomain)) {
            _settings.value = _settings.value.copy(adblockWhitelistedDomains = current)
            saveSettings()
        }
    }

    override fun removeAdblockWhitelistedDomain(domain: String) {
        val baseDomain = getBaseDomain(domain)
        val current = _settings.value.adblockWhitelistedDomains.toMutableSet()
        if (current.remove(baseDomain)) {
            _settings.value = _settings.value.copy(adblockWhitelistedDomains = current)
            saveSettings()
        }
    }

    override fun addDarkmodeWhitelistedDomain(domain: String) {
        val baseDomain = getBaseDomain(domain)
        val current = _settings.value.darkmodeWhitelistedDomains.toMutableSet()
        if (current.add(baseDomain)) {
            _settings.value = _settings.value.copy(darkmodeWhitelistedDomains = current)
            saveSettings()
        }
    }

    override fun removeDarkmodeWhitelistedDomain(domain: String) {
        val baseDomain = getBaseDomain(domain)
        val current = _settings.value.darkmodeWhitelistedDomains.toMutableSet()
        if (current.remove(baseDomain)) {
            _settings.value = _settings.value.copy(darkmodeWhitelistedDomains = current)
            saveSettings()
        }
    }

    override fun setDownloadMultiThread(enabled: Boolean) {
        _settings.value = _settings.value.copy(isDownloadMultiThread = enabled)
        saveSettings()
    }

    override fun setDownloadDirectory(dir: String) {
        _settings.value = _settings.value.copy(downloadDirectory = dir)
        saveSettings()
    }

    override fun setDeletePhysicalFile(enabled: Boolean) {
        _settings.value = _settings.value.copy(isDeletePhysicalFile = enabled)
        saveSettings()
    }

    override fun setFirstRunCompleted() {
        _settings.value = _settings.value.copy(firstRunCompleted = true)
        saveSettings()
    }

    override fun setDefaultConnectionCount(count: Int) {
        _settings.value = _settings.value.copy(defaultConnectionCount = count.coerceIn(1, 16))
        saveSettings()
    }

    override fun setAppLanguage(lang: String) {
        _settings.value = _settings.value.copy(appLanguage = lang)
        saveSettings()
    }

    override fun setAppThemeMode(theme: String) {
        val systemDark = if (theme == "system") {
            isSystemDarkMode()
        } else {
            theme == "dark"
        }
        _settings.value = _settings.value.copy(
            appThemeMode = theme,
            isDarkModeSimulated = systemDark
        )
        saveSettings()
    }

    override fun setDrawerItems(ids: List<String>) {
        _settings.value = _settings.value.copy(drawerItems = ids)
        saveSettings()
    }

    override fun setDrawerGrid(grid: String) {
        _settings.value = _settings.value.copy(drawerGrid = grid)
        saveSettings()
    }

    override fun setSpeedDialFillFrequent(enabled: Boolean) {
        _settings.value = _settings.value.copy(speedDialFillFrequent = enabled)
        saveSettings()
    }

    override fun setSpeedDialShow(enabled: Boolean) {
        _settings.value = _settings.value.copy(speedDialShow = enabled)
        saveSettings()
    }

    override fun setSpeedDialLimit(limit: Int) {
        _settings.value = _settings.value.copy(speedDialLimit = limit.coerceIn(0, 12))
        saveSettings()
    }

    fun applySettings(settings: BrowserSettings) {
        _settings.value = settings
        saveSettings()
    }

    override fun setHttpsOnlyModeEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isHttpsOnlyModeEnabled = enabled)
        saveSettings()
    }

    override fun setDoNotTrackEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isDoNotTrackEnabled = enabled)
        saveSettings()
    }

    override fun setBlockThirdPartyCookiesEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isBlockThirdPartyCookiesEnabled = enabled)
        saveSettings()
    }

    override fun setFingerprintProtectionEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isFingerprintProtectionEnabled = enabled)
        saveSettings()
    }

    override fun setReferrerControlEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isReferrerControlEnabled = enabled)
        saveSettings()
    }

    override fun setSafeBrowsingEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isSafeBrowsingEnabled = enabled)
        saveSettings()
    }

    override fun setBlockExternalAppRedirectsEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(isBlockExternalAppRedirectsEnabled = enabled)
        saveSettings()
    }

    override fun setSitePermission(domain: String, permissionType: String, granted: Boolean?) {
        val cleanDomain = domain.trim().lowercase().removePrefix("www.").removePrefix("m.")
        if (cleanDomain.isBlank()) return
        val currentPermissions = _settings.value.sitePermissions.toMutableMap()
        val siteMap = currentPermissions[cleanDomain]?.toMutableMap() ?: mutableMapOf()
        if (granted != null) {
            siteMap[permissionType] = granted
            currentPermissions[cleanDomain] = siteMap
        } else {
            siteMap.remove(permissionType)
            if (siteMap.isEmpty()) {
                currentPermissions.remove(cleanDomain)
            } else {
                currentPermissions[cleanDomain] = siteMap
            }
        }
        _settings.value = _settings.value.copy(sitePermissions = currentPermissions)
        saveSettings()
    }
}
