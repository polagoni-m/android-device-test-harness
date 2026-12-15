import subprocess

import pytest

from dth.adb import AdbError, AdbRunner, AdbTimeout, is_transient, subprocess_executor
from dth.fake import FakeAdb, timeout_exc


def runner(fake, retries=2):
    return AdbRunner(
        serial="emulator-5554",
        adb_path="adb",
        executor=fake,
        retries=retries,
        retry_delay=0,
        sleep=lambda s: None,
    )


def test_serial_is_passed_and_history_recorded():
    fake = FakeAdb().on(r"^shell getprop ro.product.model$", (0, "sdk_gphone64\n", ""))
    r = runner(fake)
    res = r.run("shell", "getprop", "ro.product.model")
    assert res.ok and res.stdout.strip() == "sdk_gphone64"
    assert fake.calls[0][:3] == ["adb", "-s", "emulator-5554"]
    assert [h.argv for h in r.history] == [["shell", "getprop", "ro.product.model"]]
    assert r.history[0].returncode == 0


def test_timeout_is_retried_then_succeeds():
    fake = FakeAdb().on(r"^shell echo hi$", timeout_exc(), (0, "hi\n", ""))
    r = runner(fake)
    assert r.run("shell", "echo", "hi").stdout == "hi\n"
    assert len(fake.calls) == 2
    assert r.history[0].returncode is None and r.history[1].attempt == 2


def test_timeout_exhausts_retries():
    fake = FakeAdb().on(r"^shell sleep", timeout_exc())
    r = runner(fake, retries=1)
    with pytest.raises(AdbTimeout):
        r.run("shell", "sleep", "100", timeout=0.1)
    assert len(fake.calls) == 2


def test_transient_transport_error_is_retried():
    fake = FakeAdb().on(r"^shell true$", (1, "", "error: device offline"), (0, "", ""))
    r = runner(fake)
    assert r.run("shell", "true").ok
    assert len(fake.calls) == 2


def test_command_failure_is_not_retried():
    fake = FakeAdb().on(r"^shell false$", (1, "", "some real failure"))
    r = runner(fake)
    with pytest.raises(AdbError) as ei:
        r.run("shell", "false")
    assert len(fake.calls) == 1
    assert ei.value.result.returncode == 1


def test_check_false_returns_failed_result():
    fake = FakeAdb().on(r"^shell false$", (1, "", "nope"))
    res = runner(fake).run("shell", "false", check=False)
    assert not res.ok and res.stderr == "nope"


def test_display_is_replayable():
    r = runner(FakeAdb())
    assert r.display(["shell", "echo hi; ls"]) == "adb -s \"$SERIAL\" shell 'echo hi; ls'"


def test_mark_and_since():
    fake = FakeAdb().on(r".", (0, "", ""))
    r = runner(fake)
    r.run("shell", "a")
    m = r.mark()
    r.run("shell", "b")
    r.run("shell", "c")
    assert [h.argv[1] for h in r.since(m)] == ["b", "c"]


def test_is_transient():
    assert is_transient("error: no devices/emulators found")
    assert is_transient("adb: device offline")
    assert not is_transient("Failure [INSTALL_FAILED_VERSION_DOWNGRADE]")


def test_real_subprocess_timeout_is_enforced():
    # The default executor must actually kill a hung process.
    with pytest.raises(subprocess.TimeoutExpired):
        subprocess_executor(["sleep", "5"], 0.2, None)
