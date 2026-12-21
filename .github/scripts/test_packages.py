"""Exercise the published APKs and a CI or fixed-signed Beta artifact on a fresh AVD."""
import os
import hashlib
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

from release_version import read_version

STABLE = "com.howmuch.app"
BETA = "com.howmuch.app.beta"
RELEASES = {
    "1.0.0": "fd842f6269c2c001718fffd1ebebb2e25baa6dc0197e3cc04c2d936818ceb076",
    "1.1.0": "a7f3243e7df64dfc1ba5656edad0ebf60243125af8140a645152f5bfe5607cb2",
    "1.2.0": "f2604a32b76881f475f66936446d61e28163bb4f6325b88158d571f1195f5bc5",
}
REPORTS = Path("device-results")
BETA_FILE = Path("packages/app-beta.apk")
STABLE_CANDIDATE = read_version()
CANDIDATE = (STABLE_CANDIDATE[0] + "-beta.1", STABLE_CANDIDATE[1])
STABLE_FILE = Path("app/build/outputs/apk/release/app-release.apk")


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def run(*args):
    return subprocess.check_output(list(map(str, args)), timeout=120, text=True).strip()


def download():
    for version, digest in (RELEASES | {
        "2.0.1": "a6627c5c4287cb568eb58c579b8ead7a1f085c6c3a7f0ebcdbea839708e2757d",
        "2.1.0": "8b8e908204878e9af4bee8d326ed402fa7af4749921d264a335c4670cf40bdd8",
        "2.1.1": "0cf314f97381ae9b4abee536ced0a689fa70864c4a60a6f9cd14a0367488a70a",
        "2.2.0": "8ad148897182e61635287ade65ad229bb7dbc2da5c70c7d7ed42e7a3e90edf13",
    }).items():
        path = Path(f"packages/v{version}.apk")
        run("curl", "--fail", "--location", "--silent", "--show-error", "--retry", "3",
            f"https://github.com/erossion/HowMuch/releases/download/v{version}/app-release.apk", "-o", path)
        require(hashlib.sha256(path.read_bytes()).hexdigest() == digest, f"Release {version} digest differs")


def shell(*args):
    return run("adb", "shell", *args)


def notice(result):
    print("::notice::" + result, flush=True)
    with (REPORTS / "checks.txt").open("a") as f:
        print(result, file=f)


def install(path, package, version, code=None):
    result = run("adb", "install", "-r", path)
    require("Success" in result, f"Install failed {path} {result}")
    info = shell("dumpsys", "package", package)
    require(re.search(r"versionName=" + re.escape(version) + r"(\s|$)", info), f"Unexpected version for {package}")
    if code is not None:
        require(re.search(rf"versionCode={code}\s", info), f"Unexpected version code for {package}")
    return re.search(r"uid[:=](\d+)", shell("pm", "list", "packages", "-U", package)
                     .split(f"package:{package} ", 1)[1]).group(1)


def launch(package):
    result = shell("am", "start", "-W", "-n", f"{package}/com.howmuch.app.ui.MainActivity")
    require("Status: ok" in result, f"Launch failed {package} {result[:180]}")
    time.sleep(2)
    require(shell("pidof", package), f"App exited: {package}")


def ui(label, package, expected, *, exact_node=None):
    last = ""
    for _ in range(6):
        try:
            shell("uiautomator", "dump", "/sdcard/hm-check.xml")
            root = ET.fromstring(shell("cat", "/sdcard/hm-check.xml"))
        except (subprocess.CalledProcessError, ET.ParseError):
            time.sleep(1)
            continue
        nodes = [n for n in root.iter("node") if n.get("package") == package]
        last = " | ".join(n.get("text", "") for n in nodes if n.get("text"))
        ET.ElementTree(root).write(REPORTS / f"{label}.xml", encoding="utf-8")
        if all(token in last for token in expected) and (
                exact_node is None or any(n.get("text") == exact_node for n in nodes)):
            return nodes
        time.sleep(1)
    raise RuntimeError(f"{label} missing {expected} in {last[:220]}")


def ledger(label, expected, package=BETA):
    nodes = ui(label + "-home", package, ["流水"], exact_node="流水")
    tab = next(n for n in nodes if n.get("text") == "流水")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", tab.get("bounds")))
    shell("input", "tap", (x1+x2)//2, (y1+y2)//2)
    return ui(label, package, expected)


def incoming(number, body):
    # Send through the emulator modem, not an intent targeted at the app.
    # The console decodes escaped Unicode and generates the GSM header and current time.
    text = "".join(f"\\u{ord(c):04x}" if not c.isascii() else c for c in body)
    result = run("adb", "emu", "sms", "send", number, text)
    require("OK" in result, "Emulator rejected incoming SMS: " + result)


def radio_status(label):
    # This runs exclusively on a new, throw-away CI emulator. No message bodies are logged.
    broadcasts = shell("dumpsys", "activity", "broadcasts", "history")
    crashes = shell("logcat", "-b", "crash", "-d")
    radio = shell("logcat", "-b", "radio", "-d")
    ops = shell("cmd", "appops", "get", BETA, "RECEIVE_SMS")
    states = {
        "SIM": shell("getprop", "gsm.sim.state"),
        "service": shell("getprop", "gsm.network.type"),
        "SMS_DELIVER": broadcasts.count("android.provider.Telephony.SMS_DELIVER"),
        "SMS_RECEIVED": broadcasts.count("android.provider.Telephony.SMS_RECEIVED"),
        "radioSMS": sum("sms" in x.lower() for x in radio.splitlines()),
        "AppOps": ops[:125].replace("\n", " "),
        "appCrash": BETA in crashes
    }
    print("::notice::" + label + " " + str(states), flush=True)
    if states["appCrash"]:
        for line in crashes.splitlines():
            if "Caused by:" in line or "Exception:" in line or "Error:" in line:
                print("::notice::" + line[:180], flush=True)


def stable_upgrade(original_uid):
    # This CI-only AVD is empty and uses the actual published APKs. No real SMS is sent.
    shell("pm", "grant", STABLE, "android.permission.RECEIVE_SMS")
    for _ in range(30):
        if shell("getprop", "gsm.sim.state").split(",")[0] in ("READY", "LOADED"):
            break
        time.sleep(1)
    incoming("95588", "您尾号4321卡支出(模拟商户甲)18.23元。")
    time.sleep(5)
    ledger("v1-record", ["18.23"], STABLE)
    notice("Synthetic 18.23 visible in installed v1.2.0 before upgrade")
    shell("am", "force-stop", STABLE)
    require(install("packages/v2.0.1.apk", STABLE,"2.0.1",7)==original_uid,"2.0.1 UID changed")
    launch(STABLE)
    ledger("v201-retained", ["1 笔","18.23"],STABLE)
    shell("am","force-stop",STABLE)
    require(install("packages/v2.1.0.apk", STABLE,"2.1.0",8)==original_uid,"2.1.0 UID changed")
    launch(STABLE)
    ledger("v210-retained", ["1 笔","18.23"],STABLE)
    shell("am","force-stop",STABLE)
    require(install("packages/v2.1.1.apk", STABLE,"2.1.1",9)==original_uid,"2.1.1 UID changed")
    launch(STABLE)
    ledger("v211-retained", ["1 笔","18.23"],STABLE)
    shell("am","force-stop",STABLE)
    require(install("packages/v2.2.0.apk", STABLE,"2.2.0",10)==original_uid,"2.2.0 UID changed")
    launch(STABLE)
    ledger("v220-retained", ["1 笔","18.23"],STABLE)
    shell("am","force-stop",STABLE)
    require(install(STABLE_FILE, STABLE, *STABLE_CANDIDATE) == original_uid, "Stable UID changed")
    launch(STABLE)
    ledger("stable-upgraded", ["1 笔", "18.23"], STABLE)
    require("android.permission.RECEIVE_SMS: granted=true" in shell("dumpsys", "package", STABLE),
            "Stable SMS permission was lost")
    notice("Upgraded installed 1.2.0 through 2.0.1, 2.1.0, 2.1.1 and 2.2.0 to " + str(STABLE_CANDIDATE) +
           " with original UID, one 18.23 record and SMS grant; release SHA256 " +
           hashlib.sha256(STABLE_FILE.read_bytes()).hexdigest())
    shell("pm", "revoke", STABLE, "android.permission.RECEIVE_SMS")
    launch(STABLE)
    incoming("95588", "您尾号4321卡支出(模拟商户丙)27.46元。")
    time.sleep(5)
    ledger("stable-revoked", ["1 笔", "18.23"], STABLE)
    notice("Stable ledger retained after restart and no new 27.46 record after revocation")


def check():
    require(os.environ.get("GITHUB_ACTIONS") == "true", "Disposable CI AVD only")
    require(run("adb", "get-serialno").startswith("emulator-") and
            shell("getprop", "ro.kernel.qemu") == "1", "Refusing non-emulator")
    require(not shell("pm", "list", "packages", STABLE), "AVD must start without HowMuch")
    REPORTS.mkdir(exist_ok=True)
    original_uid = None
    for version in RELEASES:
        uid = install(f"packages/v{version}.apk", STABLE, version)
        require(original_uid in (None, uid), "UID changed on stable upgrade")
        original_uid = uid
        launch(STABLE)
    ui("stable", STABLE, ["流水"])
    notice("Installed and launched published 1.0.0 -> 1.1.0 -> 1.2.0 with the same Android UID")
    if sys.argv[1:] == ["--stable-upgrade"]:
        return stable_upgrade(original_uid)
    beta_uid = install(BETA_FILE, BETA, *CANDIDATE)
    require(beta_uid != original_uid, "Shared UID")
    launch(BETA)
    ledger("empty", ["0 笔 · 待核对 0"])
    notice("Independent app UIDs and empty Beta ledger verified. Candidate APK SHA256 " +
           hashlib.sha256(BETA_FILE.read_bytes()).hexdigest())
    shell("pm", "grant", BETA, "android.permission.RECEIVE_SMS")
    require("android.permission.RECEIVE_SMS: granted=true" in shell("dumpsys", "package", BETA),
            "Beta SMS permission not granted")
    require("android.permission.RECEIVE_SMS: granted=true" not in shell("dumpsys", "package", STABLE),
            "Permission leaked to stable")
    for _ in range(30):
        if shell("getprop", "gsm.sim.state").split(",")[0] in ("READY", "LOADED"):
            break
        time.sleep(1)
    radio_status("before sleep")
    shell("input", "keyevent", "KEYCODE_HOME")
    shell("input", "keyevent", "KEYCODE_SLEEP")
    time.sleep(2)
    require(re.search(r"mWakefulness=(Asleep|Dozing)", shell("dumpsys", "power")), "AVD did not sleep")
    incoming("95588", "您尾号4321卡支出(模拟商户甲)18.23元。")
    time.sleep(3)
    incoming("95588", "验证码123456，您尾号4321卡支出(模拟商户乙)91.37元。")
    time.sleep(4)
    radio_status("after modem input")
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    shell("wm", "dismiss-keyguard")
    launch(BETA)
    ledger("after-sms", ["1 笔 · 待核对 1", "18.23", "支出 ¥0.00"])
    notice("Screen-off emulator SMS: one pending 18.23, zero posted expense, no second row for OTP text")
    require(install(BETA_FILE, BETA, *CANDIDATE) == beta_uid, "Beta UID changed")
    launch(BETA)
    ledger("reinstalled", ["1 笔 · 待核对 1", "18.23"])
    require("android.permission.RECEIVE_SMS: granted=true" in shell("dumpsys", "package", BETA),
            "Beta SMS permission lost during installation")
    notice("Reinstalled CI build retaining UID, pending 18.23 and SMS grant")
    shell("pm", "revoke", BETA, "android.permission.RECEIVE_SMS")
    time.sleep(2)
    launch(BETA)
    incoming("95588", "您尾号4321卡支出(模拟商户丙)27.46元。")
    time.sleep(5)
    radio_status("after permission revocation")
    ledger("revoked", ["1 笔 · 待核对 1", "18.23"])
    launch(STABLE)
    ui("stable-again", STABLE, ["流水"])
    notice("Revoked SMS permission, no new row after 27.46, and stable still launches")


if __name__ == "__main__":
    if sys.argv[1:] == ["--download"]:
        download()
    else:
        try:
            check()
        except Exception as failure:
            print("::error::" + str(failure).replace("\n", " ")[:390])
            raise
