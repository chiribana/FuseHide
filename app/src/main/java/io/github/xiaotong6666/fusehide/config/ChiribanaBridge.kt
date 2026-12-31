package io.github.xiaotong6666.fusehide.config

import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import io.github.xiaotong6666.fusehide.debug.PathDebugActions
import java.io.File
import java.util.UUID

/**
 * Root-facing file bridge used by the Chiribana provider.
 * It deliberately reuses FuseHide's existing draft/applied/reload implementations.
 */
object ChiribanaBridge {
    private fun file(context: Context, name: String): File = File(context.filesDir, name)

    private fun write(context: Context, name: String, value: JSONObject) {
        file(context, name).writeText(value.toString())
    }

    private fun listJson(values: List<String>): JSONArray = JSONArray(values)

    private fun stringList(obj: JSONObject, name: String): List<String> {
        val array = obj.optJSONArray(name) ?: return emptyList()
        return (0 until array.length()).map { array.getString(it) }
    }

    private fun configFromJson(obj: JSONObject): HideConfig {
        val rules = obj.optJSONArray("packageRules") ?: JSONArray()
        val packageRules = (0 until rules.length()).map { index ->
            val rule = rules.getJSONObject(index)
            PackageHideRule(
                packageName = rule.getString("packageName"),
                hiddenRootEntryNames = stringList(rule, "hiddenRootEntryNames"),
                hiddenRelativePaths = stringList(rule, "hiddenRelativePaths"),
            )
        }
        return HideConfig(
            enableHideAllRootEntries = obj.optBoolean("enableHideAllRootEntries", false),
            enableHideAllPublicRootEntries = obj.optBoolean("enableHideAllPublicRootEntries", false),
            hideAllRootEntriesExemptions = stringList(obj, "hideAllRootEntriesExemptions"),
            hideAllPublicRootEntriesExemptions = stringList(obj, "hideAllPublicRootEntriesExemptions"),
            hiddenRootEntryNames = stringList(obj, "hiddenRootEntryNames"),
            hiddenRelativePaths = stringList(obj, "hiddenRelativePaths"),
            hiddenPackages = stringList(obj, "hiddenPackages"),
            packageRules = packageRules,
        )
    }

    private fun configJson(config: HideConfig): JSONObject = JSONObject().apply {
        put("enableHideAllRootEntries", config.enableHideAllRootEntries)
        put("enableHideAllPublicRootEntries", config.enableHideAllPublicRootEntries)
        put("hideAllRootEntriesExemptions", listJson(config.hideAllRootEntriesExemptions))
        put("hideAllPublicRootEntriesExemptions", listJson(config.hideAllPublicRootEntriesExemptions))
        put("hiddenRootEntryNames", listJson(config.hiddenRootEntryNames))
        put("hiddenRelativePaths", listJson(config.hiddenRelativePaths))
        put("hiddenPackages", listJson(config.hiddenPackages))
        put("packageRules", JSONArray(config.packageRules.map {
            JSONObject().apply {
                put("packageName", it.packageName)
                put("hiddenRootEntryNames", listJson(it.hiddenRootEntryNames))
                put("hiddenRelativePaths", listJson(it.hiddenRelativePaths))
            }
        }))
    }

    private fun saved(context: Context): HideConfig =
        HideConfigStore.loadSavedConfigOrNull(context) ?: HideConfigDefaults.value

    private fun applied(context: Context): HideConfig? =
        HideConfigStore.fromBundle(HideConfigStore.loadInjectedProcessSnapshotBundle(context))

    private fun writeState(context: Context) {
        val savedConfig = HideConfigStore.loadSavedConfigOrNull(context)
        val appliedConfig = applied(context)
        write(context, "chiribana-saved.json", savedConfig?.let { configJson(it) } ?: JSONObject())
        write(context, "chiribana-applied.json", appliedConfig?.let { configJson(it) } ?: JSONObject())
    }

    private fun writeApps(context: Context) {
        val current = saved(context)
        val hidden = current.hiddenPackages.toSet()
        val rules = current.packageRules.associateBy { it.packageName }
        val packages = context.packageManager.getInstalledPackages(0)
            .map { it.packageName }
            .distinct()
            .sorted()
        val states = JSONObject()
        packages.forEach { pkg ->
            if (hidden.contains(pkg) || rules.containsKey(pkg)) {
                val rule = rules[pkg]
                states.put(pkg, JSONObject().apply {
                    put("enabled", true)
                    put("hiddenRootEntryNames", listJson(rule?.hiddenRootEntryNames ?: emptyList()))
                    put("hiddenRelativePaths", listJson(rule?.hiddenRelativePaths ?: emptyList()))
                })
            }
        }
        write(context, "chiribana-apps.json", JSONObject().apply {
            put("value", JSONArray(packages))
            put("states", states)
            put("hiddenPackages", listJson(current.hiddenPackages))
            put("packageRules", configJson(current).getJSONArray("packageRules"))
        })
    }

    private fun applySetting(context: Context, key: String, value: Any): Boolean {
        val current = saved(context)
        val updated = when (key) {
            "enableHideAllRootEntries" -> current.copy(enableHideAllRootEntries = value as Boolean)
            "enableHideAllPublicRootEntries" -> current.copy(enableHideAllPublicRootEntries = value as Boolean)
            "hideAllRootEntriesExemptions" -> current.copy(hideAllRootEntriesExemptions = value as List<String>)
            "hideAllPublicRootEntriesExemptions" -> current.copy(hideAllPublicRootEntriesExemptions = value as List<String>)
            "hiddenRootEntryNames" -> current.copy(hiddenRootEntryNames = value as List<String>)
            "hiddenRelativePaths" -> current.copy(hiddenRelativePaths = value as List<String>)
            "hiddenPackages" -> current.copy(hiddenPackages = value as List<String>)
            else -> return false
        }
        HideConfigStore.save(context, updated, null)
        return true
    }

    private fun applyApp(context: Context, arg: String): Boolean {
        val obj = JSONObject(arg)
        val pkg = obj.getString("package")
        val enabled = obj.getBoolean("enabled")
        val current = saved(context)
        val hidden = current.hiddenPackages.toMutableList()
        val rules = current.packageRules.toMutableList()
        val hasRules = obj.has("hiddenRootEntryNames") || obj.has("hiddenRelativePaths")
        val names = stringList(obj, "hiddenRootEntryNames")
        val paths = stringList(obj, "hiddenRelativePaths")
        if (!enabled) {
            hidden.removeAll { it == pkg }
            rules.removeAll { it.packageName == pkg }
        } else if (hasRules) {
            hidden.removeAll { it == pkg }
            rules.removeAll { it.packageName == pkg }
            if (names.isNotEmpty() || paths.isNotEmpty()) {
                rules.add(PackageHideRule(pkg, names, paths))
            } else {
                hidden.add(pkg)
            }
        } else if (rules.none { it.packageName == pkg } && !hidden.contains(pkg)) {
            hidden.add(pkg)
        }
        HideConfigStore.save(context, current.copy(hiddenPackages = hidden, packageRules = rules), null)
        return true
    }

    private fun writeRuntime(context: Context) {
        val savedConfig = HideConfigStore.loadSavedConfigOrNull(context)
        val appliedConfig = applied(context)
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        write(context, "chiribana-runtime.json", JSONObject().apply {
            put("savedAvailable", savedConfig != null)
            put("appliedAvailable", appliedConfig != null)
            put("reloadToken", HideConfigStore.savedReloadToken(context) ?: "")
            put("hiddenPackages", savedConfig?.hiddenPackages?.size ?: 0)
            put("packageRules", savedConfig?.packageRules?.size ?: 0)
            put("backend", "zygisk")
            put("appVersion", info.versionName ?: "")
            put("appVersionCode", info.longVersionCode)
        })
    }

    private fun writeProbe(context: Context, arg: String) {
        val obj = JSONObject(arg)
        val path = obj.optString("path")
        val mode = obj.optInt("mode", 0)
        val result = if (path.isBlank()) "" else PathDebugActions.runPathCheck(mode, path, "")
        write(context, "chiribana-probe.json", JSONObject().apply {
            put("path", path)
            put("mode", mode)
            put("result", result)
        })
    }

    fun handle(context: Context, method: String, arg: String?): Bundle? {
        when (method) {
            "chiribana_export" -> writeState(context)
            "chiribana_set" -> {
                val obj = JSONObject(arg ?: return Bundle.EMPTY)
                val key = obj.getString("key")
                val value = obj.get("value")
                val converted: Any = when (value) {
                    is JSONArray -> (0 until value.length()).map { value.getString(it) }
                    else -> value
                }
                if (!applySetting(context, key, converted)) return Bundle.EMPTY
                writeState(context)
            }
            "chiribana_apply" -> {
                val config = HideConfigStore.loadSavedConfigOrNull(context) ?: return Bundle.EMPTY
                val token = UUID.randomUUID().toString()
                HideConfigStore.save(context, config, token)
                HideConfigStore.sendReloadBroadcast(context, token)
                write(context, "chiribana-apply.json", JSONObject().apply {
                    put("applied", true)
                    put("token", token)
                })
            }
            "chiribana_restoreDefaults" -> {
                HideConfigStore.save(context, HideConfigDefaults.value, null)
                writeState(context)
            }
            "chiribana_runtime" -> writeRuntime(context)
            "chiribana_probe" -> {
                if (!arg.isNullOrBlank()) writeProbe(context, arg)
            }
            "chiribana_backup_import" -> {
                if (!arg.isNullOrBlank()) {
                    val config = configFromJson(JSONObject(arg))
                    HideConfigStore.save(context, config, null)
                    write(context, "chiribana-import.json", JSONObject().put("ok", true))
                    writeState(context)
                }
            }
            "chiribana_apps_export" -> writeApps(context)
            "chiribana_app_set" -> {
                if (applyApp(context, arg ?: return Bundle.EMPTY)) writeApps(context)
            }
            "chiribana_app_detail" -> {
                if (arg.isNullOrBlank()) return Bundle.EMPTY
                val current = saved(context)
                val rule = current.packageRules.firstOrNull { it.packageName == arg }
                val enabled = current.hiddenPackages.contains(arg) || rule != null
                write(context, "chiribana-app-detail.json", JSONObject().apply {
                    put("package", arg)
                    put("enabled", enabled)
                    put("hiddenRootEntryNames", listJson(rule?.hiddenRootEntryNames ?: emptyList()))
                    put("hiddenRelativePaths", listJson(rule?.hiddenRelativePaths ?: emptyList()))
                })
            }
        }
        return Bundle.EMPTY
    }
}