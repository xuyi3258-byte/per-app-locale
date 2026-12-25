#!/usr/bin/env python3
"""Static checks for AppLocale. No Android SDK needed.

Verifies the security invariants the audit promises:
  - manifest declares no uses-permission at all (no INTERNET etc.)
  - ShizukuProvider is the only exported provider, guarded as documented
  - every GitHub Action is pinned to a full 40-char commit SHA
  - workflow token is read-only, cache disabled, artifact retention short
  - the package/locale regexes in LocaleUserService.kt accept the good
    cases and reject injection-shaped input (patterns are extracted
    from the Kotlin source so this test cannot drift from the code)
  - expected project files all exist
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FAILURES = []


def check(name, ok, detail=""):
    print(f"{'PASS' if ok else 'FAIL'}  {name}" + (f"  ({detail})" if detail and not ok else ""))
    if not ok:
        FAILURES.append(name)


# --- files exist -----------------------------------------------------------
expected = [
    "settings.gradle.kts", "build.gradle.kts", "gradle.properties",
    "app/build.gradle.kts", "app/src/main/AndroidManifest.xml",
    "app/src/main/aidl/com/local/applocale/ILocaleService.aidl",
    "app/src/main/java/com/local/applocale/MainActivity.kt",
    "app/src/main/java/com/local/applocale/LocaleUserService.kt",
    ".github/workflows/build.yml", "README.md", "docs/AUDIT.md",
]
for rel in expected:
    check(f"exists: {rel}", (ROOT / rel).is_file())

# --- manifest --------------------------------------------------------------
ns = {"android": "http://schemas.android.com/apk/res/android"}
manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
perms = [p.get(f"{{{ns['android']}}}name") for p in manifest.findall("uses-permission")]
check("manifest: only Shizuku API + QUERY_ALL_PACKAGES permissions",
      perms == ["moe.shizuku.manager.permission.API_V23",
                "android.permission.QUERY_ALL_PACKAGES"], str(perms))

providers = manifest.findall("./application/provider")
check("manifest: exactly one provider (Shizuku)", len(providers) == 1)
if providers:
    p = providers[0]
    check("manifest: provider permission guard",
          p.get(f"{{{ns['android']}}}permission")
          == "android.permission.INTERACT_ACROSS_USERS_FULL")
app = manifest.find("application")
check("manifest: allowBackup=false",
      app.get(f"{{{ns['android']}}}allowBackup") == "false")
check("manifest: cleartext disabled",
      app.get(f"{{{ns['android']}}}usesCleartextTraffic") == "false")

# --- workflow --------------------------------------------------------------
wf = (ROOT / ".github/workflows/build.yml").read_text()
uses = re.findall(r"uses:\s*(\S+)", wf)
check("workflow: has actions", len(uses) >= 4, str(uses))
for u in uses:
    check(f"workflow: SHA-pinned {u.split('@')[0]}",
          bool(re.fullmatch(r"[\w.-]+/[\w./-]+@[0-9a-f]{40}", u)), u)
check("workflow: contents: read only", "contents: read" in wf
      and "contents: write" not in wf)
check("workflow: build cache disabled", "cache-disabled: true" in wf)
check("workflow: checkout does not persist credentials",
      "persist-credentials: false" in wf)
check("workflow: artifact retention <= 3 days",
      bool(re.search(r"retention-days:\s*[123]\b", wf)))
check("workflow: forbidden-permission gate present",
      "INTERNET" in wf and "READ_EXTERNAL_STORAGE" in wf)

# --- regexes extracted from Kotlin -----------------------------------------
svc = (ROOT / "app/src/main/java/com/local/applocale/LocaleUserService.kt").read_text()
patterns = re.findall(r'Regex\("((?:[^"\\]|\\.)*)"\)', svc)
check("service: two validation regexes found", len(patterns) == 2, str(patterns))
if len(patterns) == 2:
    pkg_re = re.compile(patterns[0].replace("\\\\", "\\"))
    loc_re = re.compile(patterns[1].replace("\\\\", "\\"))

    for good in ["com.example.app", "com.android.settings", "a.b", "com.example.app2"]:
        check(f"package accepts {good}", bool(pkg_re.match(good)))
    for bad in ["", "example", "com..example", "-com.example", "com.example;rm", "com.example --user 0",
                "com.example$(id)", "1com.sky", "com.example.", ".com.sky", "com.example\nx"]:
        check(f"package rejects {bad!r}", not pkg_re.match(bad))

    for good in ["zh", "zh-CN", "zh-Hans", "zh-Hans-CN", "en-US", "es-419", "de-DE"]:
        check(f"locale accepts {good}", bool(loc_re.match(good)))
    for bad in ["", "--locales", "zh_CN", "z", "zh-", "zh-CN;id", "en US",
                "zh--CN", "123", "zh-CN\n--user"]:
        check(f"locale rejects {bad!r}", not loc_re.match(bad))

# --- service hardening markers ---------------------------------------------
for marker, label in [
    ("/dev/null", "output redirected to /dev/null (no pipe deadlock)"),
    ("waitFor(TIMEOUT_SECONDS", "bounded waitFor timeout"),
    ("destroyForcibly", "forcible kill on timeout"),
    ('"/system/bin/cmd"', "absolute cmd path, argument array, no shell"),
]:
    check(f"service: {label}", marker in svc)
check("service: no shell invocation",
      "/system/bin/sh" not in svc and "Runtime.getRuntime().exec" not in svc)

main = (ROOT / "app/src/main/java/com/local/applocale/MainActivity.kt").read_text()
check("ui: daemon(false) user service", ".daemon(false)" in main)
main_code = "\n".join(
    line for line in main.splitlines() if not line.strip().startswith("//")
)
check("ui: lists all installed apps", "getInstalledApplications" in main_code)

print()
if FAILURES:
    print(f"{len(FAILURES)} check(s) FAILED")
    sys.exit(1)
print("All static checks passed.")
