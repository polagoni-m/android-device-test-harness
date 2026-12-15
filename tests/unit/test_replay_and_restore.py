import os
import subprocess

from dth.adb import CommandRecord
from dth.fake import make_device
from dth.repro import render_script


def rec(*argv, rc=0):
    return CommandRecord(0.0, list(argv), rc, 0.1, 1)


def test_repro_script_quotes_shell_commands_and_collapses_polling():
    script = render_script(
        [
            rec("shell", "am start -W -n dev.dth.probe/.MainActivity --es mode 'a b'"),
            rec("shell", "getprop sys.boot_completed"),
            rec("shell", "getprop sys.boot_completed"),
        ],
        "t::x",
    )
    lines = [ln for ln in script.splitlines() if ln.startswith("adb ")]
    assert lines[0].startswith(
        "adb -s \"$SERIAL\" shell 'am start -W -n dev.dth.probe/.MainActivity --es mode '"
    )
    assert lines[1].endswith("polled 2x")
    assert len(lines) == 2
    subprocess.run(["bash", "-n"], input=script, text=True, check=True)


def test_repro_script_home_paths_still_expand():
    apk = os.path.join(os.path.expanduser("~"), "ws", "my repo", "app.apk")
    script = render_script([rec("install", "-r", apk)], "t::y")
    line = next(ln for ln in script.splitlines() if ln.startswith("adb "))
    assert os.path.expanduser("~") not in line
    # what bash would pass to adb: the original absolute path
    argv_line = line.split("  #")[0].replace('adb -s "$SERIAL" ', "printf '%s\\n' ")
    out = subprocess.run(["bash", "-c", argv_line], capture_output=True, text=True, check=True).stdout
    assert out.splitlines() == ["install", "-r", apk]


def test_restore_settings_puts_back_or_deletes():
    dev, fake = make_device()
    fake.on(r"^shell settings ", (0, "", ""))
    fake.on(r"^shell svc power stayon", (0, "", ""))
    dev.restore_settings({"window_animation_scale": "1.0", "hide_error_dialogs": "null"})
    cmds = fake.commands()
    assert "shell settings put global window_animation_scale 1.0" in cmds
    assert "shell settings delete global hide_error_dialogs" in cmds
    assert not any("verifier_verify_adb_installs" in c for c in cmds)  # not captured -> untouched
    assert cmds[-1] == "shell svc power stayon false"
