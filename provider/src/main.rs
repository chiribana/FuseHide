use chiribana_native::{ProviderError, ProviderResult};
use serde_json::{json, Value};
use std::fs;
use std::process::{Command, ExitCode};

const APP_PACKAGE: &str = "io.github.xiaotong6666.fusehide";
const APP_FILES: &str = "/data/user/0/io.github.xiaotong6666.fusehide/files";
const URI: &str = "content://io.github.xiaotong6666.fusehide.hideconfig";

fn bridge(method: &str, arg: Option<&str>) -> Result<(), ProviderError> {
    let mut command = Command::new("content");
    command.arg("call").arg("--uri").arg(URI).arg("--method").arg(method);
    if let Some(arg) = arg {
        command.arg("--arg").arg(arg);
    }
    let output = command
        .output()
        .map_err(|error| ProviderError::new("bridge_failed", error.to_string()))?;
    if !output.status.success() {
        return Err(ProviderError::new(
            "bridge_failed",
            String::from_utf8_lossy(&output.stderr).trim().to_string(),
        ));
    }
    Ok(())
}

fn read_json(name: &str) -> Result<Value, ProviderError> {
    let path = format!("{APP_FILES}/{name}");
    let text = fs::read_to_string(&path)
        .map_err(|error| ProviderError::new("bridge_failed", error.to_string()))?;
    serde_json::from_str(&text)
        .map_err(|error| ProviderError::new("bridge_failed", error.to_string()))
}

fn sync_applied_snapshot() -> Result<(), ProviderError> {
    let src = "/data/user_de/0/com.android.providers.media.module/shared_prefs/hide_config_snapshot.xml";
    let dst_dir = format!("/data/user_de/0/{APP_PACKAGE}/shared_prefs");
    let dst = format!("{dst_dir}/hide_config_snapshot.xml");
    if !std::path::Path::new(src).is_file() {
        return Ok(());
    }
    fs::create_dir_all(&dst_dir)
        .map_err(|error| ProviderError::new("bridge_failed", error.to_string()))?;
    fs::copy(src, &dst)
        .map_err(|error| ProviderError::new("bridge_failed", error.to_string()))?;
    let uid = stat_field(&format!("/data/user/0/{APP_PACKAGE}"), "%u");
    let gid = stat_field(&format!("/data/user/0/{APP_PACKAGE}"), "%g");
    if let (Some(uid), Some(gid)) = (uid, gid) {
        let _ = Command::new("chown").arg(format!("{uid}:{gid}")).arg(&dst).status();
    }
    let _ = Command::new("chmod").arg("600").arg(&dst).status();
    let _ = Command::new("am").arg("force-stop").arg(APP_PACKAGE).status();
    Ok(())
}

fn stat_field(path: &str, format: &str) -> Option<String> {
    let output = Command::new("stat").arg("-c").arg(format).arg(path).output().ok()?;
    if !output.status.success() {
        return None;
    }
    Some(String::from_utf8_lossy(&output.stdout).trim().to_string())
}

fn call_file(method: &str, arg: Option<&str>, file: &str) -> Result<Value, ProviderError> {
    bridge(method, arg)?;
    read_json(file)
}

fn settings_values() -> Result<Value, ProviderError> {
    call_file("chiribana_export", None, "chiribana-saved.json")
}

fn settings_applied() -> Result<Value, ProviderError> {
    sync_applied_snapshot()?;
    call_file("chiribana_export", None, "chiribana-applied.json")
}

fn settings_set(args: &[String]) -> Result<Value, ProviderError> {
    if args.len() < 2 {
        return Err(ProviderError::new("invalid_arguments", "setting key and value are required"));
    }
    let value: Value = serde_json::from_str(&args[1])
        .map_err(|error| ProviderError::new("invalid_value", error.to_string()))?;
    let arg = json!({"key": args[0], "value": value}).to_string();
    bridge("chiribana_set", Some(&arg))?;
    settings_values()
}

fn settings_apply() -> Result<Value, ProviderError> {
    call_file("chiribana_apply", None, "chiribana-apply.json")
}

fn settings_restore_defaults() -> Result<Value, ProviderError> {
    bridge("chiribana_restoreDefaults", None)?;
    settings_values()
}

fn apps_list() -> Result<Value, ProviderError> {
    call_file("chiribana_apps_export", None, "chiribana-apps.json")
}

fn apps_detail(args: &[String]) -> Result<Value, ProviderError> {
    let package = args.first().ok_or_else(|| ProviderError::new("invalid_arguments", "package is required"))?;
    call_file("chiribana_app_detail", Some(package), "chiribana-app-detail.json")
}

fn apps_set(args: &[String]) -> Result<Value, ProviderError> {
    if args.len() < 2 {
        return Err(ProviderError::new("invalid_arguments", "package and enabled are required"));
    }
    let mut payload = json!({"package": args[0], "enabled": args[1] == "true"});
    if let Some(value) = args.get(2) {
        payload["hiddenRootEntryNames"] = serde_json::from_str(value)
            .map_err(|error| ProviderError::new("invalid_value", error.to_string()))?;
    }
    if let Some(value) = args.get(3) {
        payload["hiddenRelativePaths"] = serde_json::from_str(value)
            .map_err(|error| ProviderError::new("invalid_value", error.to_string()))?;
    }
    bridge("chiribana_app_set", Some(&payload.to_string()))?;
    apps_list()
}

fn runtime_status() -> Result<Value, ProviderError> {
    sync_applied_snapshot()?;
    call_file("chiribana_runtime", None, "chiribana-runtime.json")
}

fn probe_path(args: &[String]) -> Result<Value, ProviderError> {
    let path = args.first().ok_or_else(|| ProviderError::new("invalid_arguments", "path is required"))?;
    let mode: i64 = args.get(1).and_then(|value| value.parse().ok()).unwrap_or(0);
    let arg = json!({"path": path, "mode": mode}).to_string();
    call_file("chiribana_probe", Some(&arg), "chiribana-probe.json")
}

fn backup_export() -> Result<Value, ProviderError> {
    call_file("chiribana_export", None, "chiribana-saved.json")
}

fn backup_import(args: &[String]) -> Result<Value, ProviderError> {
    let arg = args.first().ok_or_else(|| ProviderError::new("invalid_arguments", "backup is required"))?;
    call_file("chiribana_backup_import", Some(arg), "chiribana-import.json")
}

fn logs_read() -> Result<Value, ProviderError> {
    let output = Command::new("logcat")
        .args(["-d", "-t", "200", "-v", "brief"])
        .output()
        .map_err(|error| ProviderError::new("log_unavailable", error.to_string()))?;
    let text = String::from_utf8_lossy(&output.stdout);
    let lines: Vec<&str> = text
        .lines()
        .filter(|line| line.to_ascii_lowercase().contains("fusehide"))
        .collect();
    let value = lines.iter().rev().take(80).rev().cloned().collect::<Vec<_>>().join("\n");
    Ok(json!({"value": value}))
}

fn update_check() -> Result<Value, ProviderError> {
    let module_dir = std::env::var("CHIRIBANA_MODULE_DIR")
        .unwrap_or_else(|_| "/data/adb/modules/zygisk_fusehide".to_string());
    let prop = fs::read_to_string(format!("{module_dir}/module.prop"))
        .map_err(|error| ProviderError::new("module_prop_missing", error.to_string()))?;
    let field = |key: &str| {
        prop.lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .unwrap_or("")
            .to_string()
    };
    Ok(json!({
        "version": field("version"),
        "versionCode": field("versionCode"),
        "feed": field("updateJson"),
    }))
}

fn dispatch(capability: &str, method: &str, args: &[String]) -> Result<ProviderResult, ProviderError> {
    let data = match (capability, method) {
        ("settings", "values") => settings_values()?,
        ("settings", "applied") => settings_applied()?,
        ("settings", "set") => settings_set(args)?,
        ("settings", "apply") => settings_apply()?,
        ("settings", "restoreDefaults") => settings_restore_defaults()?,
        ("apps", "list") => apps_list()?,
        ("apps", "detail") => apps_detail(args)?,
        ("apps", "set") => apps_set(args)?,
        ("runtime", "status") => runtime_status()?,
        ("probe", "path") => probe_path(args)?,
        ("backup", "export") => backup_export()?,
        ("backup", "import") => backup_import(args)?,
        ("logs", "read") => logs_read()?,
        ("update", "check") => update_check()?,
        ("update", "preflight") => json!({
            "supported": true,
            "installer": "root-manager",
            "requiresFullRebootForKernelChange": false,
            "writesModuleDir": false,
        }),
        _ => return Err(ProviderError::new("not_supported", "FuseHide provider method is not supported")),
    };
    Ok(ProviderResult::data(data))
}

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    chiribana_native::run(&args, |capability, method, args| dispatch(capability, method, args))
}
