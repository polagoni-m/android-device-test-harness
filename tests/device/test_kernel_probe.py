"""Kernel / userspace probes: /proc, build properties, SELinux, dmesg, HAL services."""

import re

import pytest

from dth import parsers


def test_kernel_version_consistent(device, device_info, metrics):
    proc_version = device.shell("cat /proc/version").strip()
    release = device.shell("uname -r").strip()
    assert proc_version.startswith("Linux version ")
    assert release in proc_version
    metrics.setdefault("kernel", {})["release"] = release


def test_build_props(device, device_info, metrics):
    props = device.getprops()
    assert props["ro.build.version.sdk"].isdigit()
    assert props["ro.product.cpu.abi"] in ("x86_64", "arm64-v8a")
    if device.is_emulator():
        assert props.get("ro.hardware") == "ranchu"
    # every ro.* property is read-only: setprop must fail
    rc, _ = device.shell_rc("setprop ro.build.version.sdk 1")
    assert device.getprop("ro.build.version.sdk") == props["ro.build.version.sdk"]
    metrics.setdefault("kernel", {})["ro_props"] = sum(1 for k in props if k.startswith("ro."))


def test_meminfo_matches_framework(device, metrics):
    """/proc/meminfo MemTotal (kernel) vs `dumpsys meminfo` Total RAM (framework)."""
    kernel_kb = parsers.parse_meminfo_kb(device.shell("cat /proc/meminfo"))["MemTotal"]
    dump = device.dumpsys("meminfo", "-s", timeout=120)
    m = re.search(r"Total RAM:\s*([\d,]+)K", dump)
    assert m, dump[:500]
    framework_kb = int(m.group(1).replace(",", ""))
    assert framework_kb == kernel_kb
    metrics.setdefault("kernel", {})["memtotal_kb"] = kernel_kb


def test_selinux_enforcing(device, metrics):
    mode = device.shell("getenforce").strip()
    assert mode == "Enforcing"
    metrics.setdefault("kernel", {})["selinux"] = mode


@pytest.mark.root
def test_dmesg_readable_as_root(device, need_root, metrics):
    out = device.shell("dmesg", timeout=60)
    lines = out.splitlines()
    assert len(lines) > 10
    metrics.setdefault("kernel", {})["dmesg_lines"] = len(lines)
    metrics["kernel"]["dmesg_mentions_goldfish_or_virtio"] = bool(re.search(r"goldfish|virtio", out))


def test_hal_services_registered(device, metrics):
    """AIDL HALs register with servicemanager as android.hardware.*; HIDL ones via hwservicemanager."""
    aidl = sorted(
        {m.group(1) for m in re.finditer(r"(android\.hardware\.[\w.]+)", device.shell("service list"))}
    )
    rc, hidl_out = device.shell_rc("lshal -i --neat 2>/dev/null")
    hidl = (
        sorted({m.group(1) for m in re.finditer(r"(android\.hardware\.[\w.]+@[\d.]+)", hidl_out)})
        if rc == 0
        else []
    )
    names = " ".join(aidl + hidl)
    assert "health" in names, "health HAL (battery) must be registered"
    assert "sensors" in names, "sensors HAL must be registered"
    metrics.setdefault("kernel", {})["hal_services"] = {"aidl": len(aidl), "hidl": len(hidl)}
