"""Fab's published Unreal Engine compatibility and per-profile reminder state."""
import re


ENABLED = "compatibility_enabled"
INTERVAL = "compatibility_minutes"
DEFAULTS = {ENABLED: True, INTERVAL: 1440}
HIDDEN_RELEASE = "compatibility:hidden_release"
LAST_NOTICE = "compatibility:last_notice"
UNKNOWN = {"status": "unknown", "versions": []}
NOT_UNREAL = {"status": "not_unreal", "versions": []}


def version_key(version):
    major, minor = version.split(".")
    return int(major), int(minor)


def declared_versions(payload):
    if payload["assetFormatType"]["code"] != "unreal-engine":
        raise ValueError("Unexpected compatibility format")
    entries = payload["versions"]
    if not isinstance(entries, list):
        raise ValueError("Invalid Unreal Engine compatibility list")
    versions = set()
    for entry in entries:
        raw = entry["engineVersions"]
        if not isinstance(raw, list) or not raw:
            raise ValueError("Missing declared Unreal Engine versions")
        for value in raw:
            match = re.fullmatch(r"UE_(\d{1,3})\.(\d{1,3})(?:\.\d{1,3})?", value)
            if not match:
                raise ValueError("Unrecognized Unreal Engine version")
            versions.add(tuple(map(int, match.groups())))
    return [f"{major}.{minor}" for major, minor in sorted(versions)]


def has_unreal(detail):
    formats = detail.get("assetFormats")
    if not isinstance(formats, list):
        return None
    return any(item["assetFormatType"]["code"] == "unreal-engine" for item in formats)


def bundle_snapshot(db, members, active_ids):
    if not isinstance(members, list) or not members:
        return UNKNOWN
    shared = None
    for member in members:
        if not isinstance(member, str) or member not in active_ids:
            return UNKNOWN
        snapshot = db.source(member, "compatibility") or UNKNOWN
        if snapshot.get("status") == "not_unreal":
            continue
        if not snapshot.get("versions"):
            return UNKNOWN
        versions = set(snapshot["versions"])
        shared = versions if shared is None else shared & versions
    if shared is None:
        return NOT_UNREAL
    return {"status": "declared", "versions": sorted(shared, key=version_key)}


def version_ranges(versions):
    ranges = []
    previous = None
    for major, minor in sorted({version_key(version) for version in versions}):
        label = f"{major}.{minor}"
        if previous == (major, minor - 1):
            ranges[-1] = f"{start} ... {label}"
        else:
            start = label
            ranges.append(label)
        previous = (major, minor)
    return ", ".join(ranges)


def version_label(snapshot):
    versions = snapshot.get("versions")
    if versions:
        return version_ranges(versions)
    if snapshot.get("status") == "declared":
        return "No shared version"
    return "—"


def release(db):
    highest = (db.meta("engine_release") or {}).get("highest", [])
    return f"{highest[0]}.{highest[1]}" if len(highest) >= 2 else ""


def product_mute(db, uid):
    return db.meta(f"compatibility:mute:{uid}", "")


def set_product_mute(db, uid, version=""):
    with db.db:
        db.set_meta(f"compatibility:mute:{uid}", version)


def missing(db, version):
    if not version or db.meta(HIDDEN_RELEASE) == version:
        return []
    products = db.products()
    missing_products = []
    for uid in db.meta("active_product_ids", list(products)):
        if uid not in products or product_mute(db, uid) in ("all", version):
            continue
        snapshot = db.source(uid, "compatibility") or UNKNOWN
        versions = snapshot["versions"]
        if (versions or snapshot.get("status") == "declared") and version not in versions:
            missing_products.append((uid, products[uid], versions))
    return sorted(missing_products, key=lambda item: (item[1]["title"].casefold(), item[0]))


def due(db, version, config, clock):
    last = db.meta(LAST_NOTICE) or {}
    return config.get(ENABLED, True) and (
        last.get("version") != version or clock >= last["time"] + config.get(INTERVAL, 1440) * 60)


def remember(db, version, clock):
    with db.db:
        db.set_meta(LAST_NOTICE, {"version": version, "time": clock})
