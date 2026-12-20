#!/usr/bin/env python3
"""
Automated live tests against a REAL OpenSim, no manual steps.

    python3 tools/opensim/live.py                  # generated OAR: login, terrain, prims, mesh, sculpt, textures, particles
    python3 tools/opensim/live.py --profile dense-pbr  # run a deterministic self-contained workload profile benchmark
    python3 tools/opensim/live.py --all-profiles       # run all four canonical workload profiles sequentially
    python3 tools/opensim/live.py --include-probes # also run experimental simulator probes (e.g. MaterialIdsOpenSimLiveTest)
    python3 tools/opensim/live.py --big            # also downloads (cached) and loads a real-world OAR, then runs the big-content test
    python3 tools/opensim/live.py --prepare-big-oar  # download/verify the big real-world OAR and generate its .ids sidecar, then exit
    python3 tools/opensim/live.py --prefetch-big-oar # alias for --prepare-big-oar
    python3 tools/opensim/live.py --keep           # leave OpenSim running afterwards (default port 9002), for poking at it
    python3 tools/opensim/live.py --oar PATH       # additionally load your own OAR (.oar / .tgz) and run the big-content test on it

What it does: downloads OpenSim 0.9.3.0 (cached in ~/.cache/linkpoint-opensim) and verifies its SHA-256 digest,
configures a standalone grid (default login port 9002 / UDP 9100 / neighbour UDP 9101), answers the first-run prompts,
creates the accounts "Linky Tester" and "Linky Friend", builds a test OAR with `./gradlew --no-daemon :mockgrid:runOar`,
loads it, runs the stable OpenSim live suites through Gradle, then stops OpenSim. Exit code = test result.

Needs: python3, java 17+, curl, unzip, .NET 8 runtime (`dotnet`) and libgdiplus
(Debian/Ubuntu: apt-get install -y dotnet-sdk-8.0 libgdiplus).
"""
import argparse, hashlib, json, os, re, shutil, ssl, stat, subprocess, sys, tarfile, time, urllib.error, urllib.request, zipfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
CACHE = os.path.expanduser("~/.cache/linkpoint-opensim")
WORK = os.environ.get("OPENSIM_WORK", "/tmp/linkpoint-opensim")
VERSION = "0.9.3.0"
DEFAULT_DIST = "https://github.com/opensim/opensim/releases/download/r04ca1d9/LastDotNetBuild.zip"
DEFAULT_DIST_SHA256 = "e224f9bb3009e5b4df1f01002c7e04925cec0777d8142784fbe861a227efe1ac"
DIST = os.environ.get("OPENSIM_DIST_URL", DEFAULT_DIST)
DIST_SHA256 = os.environ.get(
    "OPENSIM_DIST_SHA256",
    "" if "OPENSIM_DIST_URL" in os.environ and os.environ["OPENSIM_DIST_URL"] != DEFAULT_DIST else DEFAULT_DIST_SHA256,
)
def parse_url_list(raw):
    """Parse a comma-, whitespace-, or newline-separated URL list, ignoring empty tokens and duplicates."""
    if not raw:
        return []
    urls = []
    seen = set()
    for token in re.split(r"[\s,]+", raw.strip()):
        if token and token not in seen:
            seen.add(token)
            urls.append(token)
    return urls

DEFAULT_BIG_OAR_TAG = "opensim-oar-furniture-vault-497ff7cb"
DEFAULT_BIG_OAR = (
    f"https://github.com/Kaleaon/Linkpoint-Android/releases/download/"
    f"{DEFAULT_BIG_OAR_TAG}/OAR-Furniture_Vault(1X1).tgz"
)
DEFAULT_BIG_OAR_SHA256 = "497ff7cba7e5e2db0e40195ab0a80e5488839948848e6a6f32c8f4e618643b88"
BIG_OAR_FILENAME = "OAR-Furniture_Vault(1X1).tgz"
BIG_OAR = os.environ.get("OPENSIM_BIG_OAR_URL", DEFAULT_BIG_OAR)
BIG_OAR_MIRROR_URLS = tuple(parse_url_list(os.environ.get("OPENSIM_BIG_OAR_MIRROR_URLS", "")))
BIG_OAR_SHA256 = os.environ.get(
    "OPENSIM_BIG_OAR_SHA256",
    "" if "OPENSIM_BIG_OAR_URL" in os.environ and os.environ["OPENSIM_BIG_OAR_URL"] != DEFAULT_BIG_OAR else DEFAULT_BIG_OAR_SHA256,
)

def resolve_big_oar_urls(big_oar=None, mirror_urls=None):
    """Return ordered download URLs for the big OAR, placing configured mirrors before DEFAULT_BIG_OAR."""
    target = BIG_OAR if big_oar is None else big_oar
    mirrors = BIG_OAR_MIRROR_URLS if mirror_urls is None else tuple(mirror_urls)
    if target != DEFAULT_BIG_OAR:
        return (target,)
    urls = list(mirrors)
    if target not in urls:
        urls.append(target)
    return tuple(urls)

BIG_OAR_URLS = resolve_big_oar_urls()
DEFAULT_CURL_CONNECT_TIMEOUT = 30
DEFAULT_CURL_SPEED_LIMIT = 32768
DEFAULT_CURL_SPEED_TIME = 60
DEFAULT_DOWNLOAD_MAX_TIME = 1800
DEFAULT_CURL_MAX_TIME = DEFAULT_DOWNLOAD_MAX_TIME
DEFAULT_PREFLIGHT_MAX_TIME = 30
DOWNLOAD_ATTEMPTS_PER_URL = 2
DOWNLOAD_RETRY_BACKOFF_SECONDS = 2.0
NON_RETRYABLE_TLS_CURL_EXIT_CODES = frozenset({35, 51, 58, 59, 60, 77, 83, 90, 91})
NON_RETRYABLE_HTTP_STATUS_CODES = frozenset({404, 410})
BIG_OAR_FAILURE_REMEDIATION = (
    f"Configure the OPENSIM_BIG_OAR_MIRROR_URLS repository variable (or environment variable) "
    f"with a verified mirror URL hosting {BIG_OAR_FILENAME} (SHA-256 {DEFAULT_BIG_OAR_SHA256}), "
    f"or publish the verified archive to GitHub Release tag '{DEFAULT_BIG_OAR_TAG}'."
)

def _env_positive_int(env, key, default):
    raw = (env.get(key) or "").strip()
    if not raw:
        return default
    try:
        value = int(raw)
    except ValueError:
        sys.exit(f"invalid {key}={raw!r}: must be a positive integer")
    if value <= 0:
        sys.exit(f"invalid {key}={raw!r}: must be a positive integer")
    return value

def _resolve_download_max_time(env=None):
    source = os.environ if env is None else env
    if (source.get("OPENSIM_CURL_MAX_TIME") or "").strip():
        return _env_positive_int(source, "OPENSIM_CURL_MAX_TIME", DEFAULT_CURL_MAX_TIME)
    return _env_positive_int(source, "OPENSIM_DOWNLOAD_MAX_TIME", DEFAULT_DOWNLOAD_MAX_TIME)

def build_curl_download_flags(env=None):
    source = os.environ if env is None else env
    connect_timeout = _env_positive_int(source, "OPENSIM_CURL_CONNECT_TIMEOUT", DEFAULT_CURL_CONNECT_TIMEOUT)
    speed_limit = _env_positive_int(source, "OPENSIM_CURL_SPEED_LIMIT", DEFAULT_CURL_SPEED_LIMIT)
    speed_time = _env_positive_int(source, "OPENSIM_CURL_SPEED_TIME", DEFAULT_CURL_SPEED_TIME)
    max_time = _resolve_download_max_time(source)
    return (
        "-fsSL",
        "--connect-timeout", str(connect_timeout),
        "--speed-limit", str(speed_limit),
        "--speed-time", str(speed_time),
        "-m", str(max_time),
        "--retry", "0",
    )

def build_curl_preflight_flags(env=None):
    source = os.environ if env is None else env
    connect_timeout = _env_positive_int(source, "OPENSIM_CURL_CONNECT_TIMEOUT", DEFAULT_CURL_CONNECT_TIMEOUT)
    max_time = min(_resolve_download_max_time(source), DEFAULT_PREFLIGHT_MAX_TIME)
    return (
        "-sS",
        "-I",
        "-L",
        "--connect-timeout", str(connect_timeout),
        "-m", str(max_time),
        "-o", os.devnull,
        "-w", "%{http_code}",
    )

DOWNLOAD_MAX_TIME = _resolve_download_max_time()
CURL_DOWNLOAD_FLAGS = build_curl_download_flags()
CURL_PREFLIGHT_FLAGS = build_curl_preflight_flags()
LOGIN_PORT = int(os.environ.get("OPENSIM_LOGIN_PORT", "9002"))
UDP_PORT = int(os.environ.get("OPENSIM_UDP_PORT", "9100"))
NEIGHBOUR_UDP = int(os.environ.get("OPENSIM_NEIGHBOUR_UDP_PORT", "9101"))
REGION = "Test Isle"
NEIGHBOUR = "Neighbour Isle"  # east of REGION: real teleport and border-crossing tests
USER, PASSWORD = "Linky Tester", "testpass1"
USER2, PASSWORD2 = "Linky Friend", "testpass2"  # second avatar: IM, friend and teleport offers, radar
STABLE_LIVE_TESTS = [
    "app.linkpoint.core.OpenSimLiveTest",
    "app.linkpoint.core.OpenSimLiveSessionTest",
    "app.linkpoint.core.OpenSimLiveSocialTest",
]
PROBE_LIVE_TESTS = [
    "app.linkpoint.core.MaterialIdsOpenSimLiveTest",
]
WORKLOAD_BENCHMARK_TEST = "app.linkpoint.core.OpenSimWorkloadBenchmarkTest"
DEFAULT_WORKLOAD_SEED = 1337
CANONICAL_WORKLOAD_PROFILES = (
    "sparse-baseline",
    "dense-pbr",
    "crowded-avatars",
    "teleport-churn",
)

def default_regions(udp_port=UDP_PORT, neighbour_udp=NEIGHBOUR_UDP):
    return [
        {
            "name": REGION,
            "uuid": "11111111-2222-3333-4444-aaaaaaaaaaaa",
            "location": "1000,1000",
            "udp_port": udp_port,
            "region_index": 0,
        },
        {
            "name": NEIGHBOUR,
            "uuid": "11111111-2222-3333-4444-bbbbbbbbbbbb",
            "location": "1001,1000",
            "udp_port": neighbour_udp,
            "region_index": 1,
        },
    ]

def default_accounts():
    return [
        (USER, PASSWORD, "linky@example.com"),
        (USER2, PASSWORD2, "friend@example.com"),
    ]

def resolve_profile_spec(profile_name, udp_port=UDP_PORT, neighbour_udp=NEIGHBOUR_UDP):
    if profile_name not in CANONICAL_WORKLOAD_PROFILES:
        sys.exit(
            f"unknown workload profile {profile_name!r}; expected one of: {', '.join(CANONICAL_WORKLOAD_PROFILES)}"
        )
    if profile_name == "sparse-baseline":
        return {
            "name": profile_name,
            "regions": [default_regions(udp_port, neighbour_udp)[0]],
            "accounts": default_accounts(),
        }
    if profile_name == "dense-pbr":
        return {
            "name": profile_name,
            "regions": [default_regions(udp_port, neighbour_udp)[0]],
            "accounts": default_accounts(),
        }
    if profile_name == "crowded-avatars":
        return {
            "name": profile_name,
            "regions": [default_regions(udp_port, neighbour_udp)[0]],
            "accounts": [
                (USER, PASSWORD, "linky@example.com"),
                (USER2, PASSWORD2, "friend@example.com"),
                ("Linky Crowd1", "testpass3", "crowd1@example.com"),
                ("Linky Crowd2", "testpass4", "crowd2@example.com"),
                ("Linky Crowd3", "testpass5", "crowd3@example.com"),
                ("Linky Crowd4", "testpass6", "crowd4@example.com"),
            ],
        }
    # teleport-churn: three adjacent regions with distinct texture sets
    third_udp = max(udp_port, neighbour_udp) + 1
    return {
        "name": profile_name,
        "regions": [
            *default_regions(udp_port, neighbour_udp),
            {
                "name": "Churn Isle",
                "uuid": "11111111-2222-3333-4444-cccccccccccc",
                "location": "1002,1000",
                "udp_port": third_udp,
                "region_index": 2,
            },
        ],
        "accounts": default_accounts(),
    }

def log(*a): print("[live]", *a, flush=True)

def need(cmd, hint):
    if not shutil.which(cmd): sys.exit(f"missing '{cmd}': {hint}")

def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1 << 20)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()

def _remove_if_exists(path):
    if os.path.exists(path):
        try:
            os.remove(path)
        except OSError:
            pass

def preflight_url_status(url):
    """Run a lightweight curl HEAD request and return the final HTTP status code, or None if inconclusive."""
    if not isinstance(url, str) or not url.lower().startswith(("http://", "https://")):
        return None
    try:
        res = subprocess.run(
            ["curl", *CURL_PREFLIGHT_FLAGS, url],
            capture_output=True,
            text=True,
            check=False,
        )
    except OSError:
        return None
    raw_code = (res.stdout or "").strip()
    if re.fullmatch(r"\d{3}", raw_code):
        code = int(raw_code)
        if code > 0:
            return code
    return None

def _format_download_failure(dest, url_list, errors, remediation=None):
    if remediation is None and not os.path.basename(dest).startswith("opensim-"):
        remediation = BIG_OAR_FAILURE_REMEDIATION
    if len(errors) == 1:
        base = errors[0]
    else:
        base = f"all download attempts failed for {dest} (checked {', '.join(url_list)}): " + "; ".join(errors)
    if remediation:
        return f"{base}. Remediation: {remediation}"
    return base

def download(url, dest, expected_sha256, remediation=None):
    if isinstance(url, str):
        url_list = [url.strip()] if url.strip() else []
    else:
        url_list = [u.strip() for u in url if isinstance(u, str) and u.strip()]
    if not url_list:
        sys.exit(f"no download URLs provided for {dest}")
    url_desc = url_list[0] if len(url_list) == 1 else ", ".join(url_list)
    expected = (expected_sha256 or "").strip().lower()
    if not re.fullmatch(r"[0-9a-f]{64}", expected):
        sys.exit(f"missing or invalid expected SHA-256 for {url_desc}: {expected_sha256!r} (set OPENSIM_DIST_SHA256 / OPENSIM_BIG_OAR_SHA256)")
    if os.path.exists(dest):
        actual = sha256_file(dest) if os.path.getsize(dest) > 0 else ""
        if actual == expected:
            log(f"verified SHA-256 ({actual[:12]}...) for {os.path.basename(dest)}")
            return dest
        log(f"SHA-256 mismatch for cached {dest}: expected {expected}, got {actual or 'empty'}; removing and re-downloading")
        os.remove(dest)
        _remove_if_exists(dest + ".ids")
    os.makedirs(os.path.dirname(os.path.abspath(dest)), exist_ok=True)
    tmp = dest + ".part"
    attempts_per_url = max(2, DOWNLOAD_ATTEMPTS_PER_URL)
    errors = []
    # curl honours the proxy settings of sandboxes and CI (urllib can ignore them and hang).
    use_curl = bool(shutil.which("curl"))
    try:
        for candidate_url in url_list:
            _remove_if_exists(tmp)
            if use_curl:
                preflight_status = preflight_url_status(candidate_url)
                if preflight_status in NON_RETRYABLE_HTTP_STATUS_CODES:
                    err = f"preflight failed (non-retryable HTTP {preflight_status}): {candidate_url}"
                    log(err)
                    errors.append(err)
                    continue
            allow_resume = True
            for attempt in range(1, attempts_per_url + 1):
                resuming = use_curl and allow_resume and os.path.exists(tmp) and os.path.getsize(tmp) > 0
                if not resuming:
                    _remove_if_exists(tmp)
                log("resuming" if resuming else "downloading", candidate_url)
                if use_curl:
                    cmd = ["curl", *CURL_DOWNLOAD_FLAGS]
                    if resuming:
                        cmd.extend(["-C", "-"])
                    cmd.extend(["-o", tmp, candidate_url])
                    rc = subprocess.call(cmd)
                    if rc == 33 and resuming:
                        log(f"server rejected byte-range resume (curl exit 33), retrying from byte 0: {candidate_url}")
                        _remove_if_exists(tmp)
                        allow_resume = False
                        cmd = ["curl", *CURL_DOWNLOAD_FLAGS, "-o", tmp, candidate_url]
                        rc = subprocess.call(cmd)
                    if rc != 0:
                        if rc == 33:
                            _remove_if_exists(tmp)
                            allow_resume = False
                        if rc in NON_RETRYABLE_TLS_CURL_EXIT_CODES:
                            _remove_if_exists(tmp)
                            err = f"download failed (non-retryable TLS curl exit {rc}): {candidate_url}"
                            log(err)
                            errors.append(err)
                            break
                        err = f"download failed (curl exit {rc}): {candidate_url}"
                        log(err)
                        errors.append(err)
                        if attempt < attempts_per_url and DOWNLOAD_RETRY_BACKOFF_SECONDS > 0:
                            time.sleep(DOWNLOAD_RETRY_BACKOFF_SECONDS)
                        continue
                else:
                    try:
                        with urllib.request.urlopen(candidate_url, timeout=120) as r, open(tmp, "wb") as f:
                            shutil.copyfileobj(r, f, 1 << 20)
                    except OSError as exc:
                        _remove_if_exists(tmp)
                        if isinstance(exc, urllib.error.HTTPError) and exc.code in NON_RETRYABLE_HTTP_STATUS_CODES:
                            err = f"download failed (non-retryable HTTP {exc.code}): {candidate_url}"
                            log(err)
                            errors.append(err)
                            break
                        is_tls_error = isinstance(exc, ssl.SSLError) or (
                            isinstance(exc, urllib.error.URLError) and isinstance(exc.reason, ssl.SSLError)
                        )
                        if is_tls_error:
                            err = f"download failed (non-retryable TLS error: {exc}): {candidate_url}"
                            log(err)
                            errors.append(err)
                            break
                        err = f"download failed ({exc}): {candidate_url}"
                        log(err)
                        errors.append(err)
                        if attempt < attempts_per_url and DOWNLOAD_RETRY_BACKOFF_SECONDS > 0:
                            time.sleep(DOWNLOAD_RETRY_BACKOFF_SECONDS)
                        continue
                actual = sha256_file(tmp)
                if actual != expected:
                    _remove_if_exists(tmp)
                    err = f"SHA-256 mismatch for {dest} ({candidate_url}): expected {expected}, got {actual}"
                    log(err)
                    errors.append(err)
                    break
                log(f"verified SHA-256 ({actual[:12]}...) for {os.path.basename(dest)}")
                os.replace(tmp, dest)
                _remove_if_exists(dest + ".ids")
                return dest
        _remove_if_exists(tmp)
    except BaseException:
        _remove_if_exists(tmp)
        raise
    sys.exit(_format_download_failure(dest, url_list, errors, remediation=remediation))

def safe_extract_zip(zip_path, dest_dir):
    """Extract a ZIP archive into dest_dir after validating every entry against path traversal and symlinks."""
    dest_real = os.path.realpath(dest_dir)
    with zipfile.ZipFile(zip_path) as z:
        entries = []
        for info in z.infolist():
            mode = info.external_attr >> 16
            ftype = stat.S_IFMT(mode)
            if stat.S_ISLNK(mode):
                raise ValueError(f"refusing to extract symlink entry from ZIP: {info.filename!r}")
            if ftype not in (0, stat.S_IFREG, stat.S_IFDIR):
                raise ValueError(f"refusing to extract non-regular entry from ZIP: {info.filename!r} (mode {oct(mode)})")
            raw = info.filename
            if not raw or "\x00" in raw:
                raise ValueError(f"refusing to extract invalid ZIP entry name: {raw!r}")
            if raw.startswith(("/", "\\")) or re.match(r"^[A-Za-z]:", raw):
                raise ValueError(f"refusing to extract absolute path from ZIP: {raw!r}")
            parts = re.split(r"[/\\]", raw)
            if ".." in parts:
                raise ValueError(f"refusing to extract parent directory traversal from ZIP: {raw!r}")
            norm_rel = os.path.normpath(raw.replace("\\", "/"))
            if norm_rel in ("", "."):
                if info.is_dir():
                    continue
                raise ValueError(f"refusing to extract invalid ZIP entry path: {raw!r}")
            target = os.path.realpath(os.path.join(dest_real, norm_rel))
            if os.path.commonpath([dest_real, target]) != dest_real or (not info.is_dir() and target == dest_real):
                raise ValueError(f"refusing to extract ZIP entry outside target directory: {raw!r}")
            entries.append((info, target, mode))
        os.makedirs(dest_real, exist_ok=True)
        for info, target, mode in entries:
            if info.is_dir():
                os.makedirs(target, exist_ok=True)
                continue
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with z.open(info, "r") as src, open(target, "wb") as dst:
                shutil.copyfileobj(src, dst, 1 << 20)
            if mode and (stat.S_IMODE(mode) & 0o111):
                os.chmod(target, 0o755)

def _replace_ini(text, pattern, repl, label, count=0, flags=0):
    updated, n = re.subn(pattern, repl, text, count=count, flags=flags)
    if n == 0:
        raise RuntimeError(f"OpenSim config template mismatch: expected pattern for {label} ({pattern!r})")
    return updated

def validate_ports(login_port, udp_port, neighbour_udp, extra_udp_ports=()):
    for name, port in (("login port", login_port), ("UDP port", udp_port), ("neighbour UDP port", neighbour_udp)):
        if not (1 <= port <= 65535):
            sys.exit(f"invalid {name}: {port} (must be 1..65535)")
    if udp_port == neighbour_udp:
        sys.exit(f"UDP port and neighbour UDP port must differ (both {udp_port})")
    seen_udp = {udp_port, neighbour_udp}
    for port in extra_udp_ports:
        if not (1 <= port <= 65535):
            sys.exit(f"invalid region UDP port: {port} (must be 1..65535)")
        if port in seen_udp:
            sys.exit(f"duplicate region UDP port: {port}")
        seen_udp.add(port)

def resolve_test_selection(tests_arg, include_probes):
    if tests_arg:
        selected = list(tests_arg)
    else:
        selected = list(STABLE_LIVE_TESTS)
        if include_probes:
            selected.extend(PROBE_LIVE_TESTS)
    enable_material_probe = include_probes or any("MaterialIds" in t for t in selected)
    return selected, enable_material_probe

class OpenSim:
    def __init__(self, work=WORK, cache=CACHE, login_port=LOGIN_PORT, udp_port=UDP_PORT, neighbour_udp=NEIGHBOUR_UDP, regions=None, accounts=None):
        self.work = work
        self.cache = cache
        self.login_port = login_port
        self.udp_port = udp_port
        self.neighbour_udp = neighbour_udp
        self.regions = list(regions) if regions is not None else default_regions(udp_port, neighbour_udp)
        self.accounts = list(accounts) if accounts is not None else default_accounts()
        self.bin = os.path.join(self.work, "opensim", "bin")
        self.logfile = os.path.join(self.work, "opensim.log")
        self.proc = None
        self._log_fp = None
        self.pos = 0

    def configure(self):
        archive = download(DIST, os.path.join(self.cache, f"opensim-{VERSION}.zip"), expected_sha256=DIST_SHA256)
        safe_extract_zip(archive, self.work)
        if not os.path.exists(self.bin) and os.path.exists(os.path.join(self.work, "bin")):
            self.bin = os.path.join(self.work, "bin")
        b = self.bin
        shutil.copy(f"{b}/OpenSim.ini.example", f"{b}/OpenSim.ini")
        shutil.copy(f"{b}/config-include/StandaloneCommon.ini.example", f"{b}/config-include/StandaloneCommon.ini")
        with open(f"{b}/OpenSim.ini", encoding="utf-8") as f:
            ini = f.read()
        ini = _replace_ini(
            ini,
            r'^\s*;*\s*Include-Architecture = "config-include/Standalone\.ini"',
            '    Include-Architecture = "config-include/Standalone.ini"',
            "Include-Architecture",
            flags=re.M,
        )
        ini = _replace_ini(
            ini,
            r'PublicPort = "9000"',
            f'PublicPort = "{self.login_port}"',
            "PublicPort",
        )
        ini = _replace_ini(
            ini,
            r'^\s*;*\s*http_listener_port = 9000',
            f'    http_listener_port = {self.login_port}',
            "http_listener_port",
            flags=re.M,
        )
        # Profiles: without a profile service OpenSim never answers AvatarPropertiesRequest.
        ini = _replace_ini(
            ini,
            r'^\s*;+\s*ProfileServiceURL = .*$',
            f'  ProfileServiceURL = "http://127.0.0.1:{self.login_port}"',
            "ProfileServiceURL",
            count=1,
            flags=re.M,
        )
        with open(f"{b}/OpenSim.ini", "w", encoding="utf-8") as f:
            f.write(ini)
        with open(f"{b}/config-include/StandaloneCommon.ini", encoding="utf-8") as f:
            common = f.read()
        primary_region = self.regions[0]["name"]
        # A default region is what gives new accounts a home ("Unable to set home for account" otherwise): teleport home needs one.
        common = _replace_ini(
            common,
            r'^\s*Region_Welcome_Area = .*$',
            f'    Region_{primary_region.replace(" ", "_")} = "DefaultRegion, DefaultHGRegion, FallbackRegion"',
            "Region_Welcome_Area",
            count=1,
            flags=re.M,
        )
        common = _replace_ini(
            common,
            r'(\[UserProfilesService\]\s*(?:;[^\n]*\n\s*)*)Enabled = false',
            r'\1Enabled = true',
            "UserProfilesService Enabled",
            count=1,
        )
        with open(f"{b}/config-include/StandaloneCommon.ini", "w", encoding="utf-8") as f:
            f.write(common)
        os.makedirs(f"{b}/Regions", exist_ok=True)
        region_blocks = []
        for r in self.regions:
            region_blocks.append(
                f"[{r['name']}]\nRegionUUID = {r['uuid']}\nLocation = {r['location']}\nSizeX = 256\nSizeY = 256\n"
                f"InternalAddress = 0.0.0.0\nInternalPort = {r['udp_port']}\nAllowAlternatePorts = False\nExternalHostName = 127.0.0.1\n"
            )
        with open(f"{b}/Regions/Regions.ini", "w", encoding="utf-8") as f:
            f.write("\n".join(region_blocks))

    def start(self):
        self._log_fp = open(self.logfile, "w", encoding="utf-8")
        try:
            self.proc = subprocess.Popen(
                ["dotnet", "OpenSim.dll", "-console=basic"],
                cwd=self.bin,
                stdin=subprocess.PIPE,
                stdout=self._log_fp,
                stderr=subprocess.STDOUT,
                text=True,
                bufsize=1,
            )
        except Exception:
            self._log_fp.close()
            self._log_fp = None
            raise

    def text(self):
        with open(self.logfile, encoding="utf-8", errors="replace") as f:
            return f.read()

    def send(self, line): self.proc.stdin.write(line + "\n"); self.proc.stdin.flush()

    # Answers to the console's interactive prompts, matched against the end of the log.
    PROMPTS = [(r"existing estate \(yes/no\)\? \[.*\]: $", "yes"), (r"[Nn]ame of estate to join.*: $", "Test Estate"),
               (r"New estate name \[.*\]: $", "Test Estate"), (r"Estate owner first name \[.*\]: $", "Test"),
               (r"Estate owner last name \[.*\]: $", "Owner"), (r"Password: $", "ownerpass"), (r"Email: $", "owner@example.com"),
               (r"User ID \(.*\) ?\[.*\]: $", ""), (r"User ID \[.*\]: $", ""), (r"Model name \[.*\]: $", ""), (r"Estate name to join \[.*\]: $", "Test Estate")]

    def wait(self, pattern, timeout=300, what=None):
        """Wait for a regex in new log output, answering known prompts as they appear."""
        end = time.time() + timeout; rx = re.compile(pattern)
        while time.time() < end:
            if self.proc.poll() is not None: sys.exit(f"OpenSim exited early (code {self.proc.returncode}); see {self.logfile}\n" + self.text()[-1500:])
            t = self.text()[self.pos:]
            m = rx.search(t)
            if m: self.pos += m.end(); return
            for p, ans in self.PROMPTS:
                if re.search(p, t[-200:]):
                    self.pos += len(t)  # consume exactly the prompt just answered; later output stays unread
                    self.send(ans); time.sleep(0.3)
                    break
            time.sleep(0.3)
        sys.exit(f"timed out waiting for {what or pattern}; see {self.logfile}\n" + self.text()[-1500:])

    def boot(self):
        region_alt = "|".join(re.escape(r["name"]) for r in self.regions)
        self.start(); self.wait(rf"Region \((?:{region_alt}|root)\) # ", 300, "OpenSim console")
        log("OpenSim is up")
        for username, password, email in self.accounts:
            self.send(f"create user {username} {password} {email}"); self.wait(r"created successfully", 60, f"account creation ({username})")
            log("account created:", username)

    def load_oar(self, path, merge, region=None):
        target_region = region or self.regions[0]["name"]
        flags = "--merge --force-parcels" if merge else "--force-terrain --force-parcels"  # parcels carry the music/media settings
        self.send(f'change region "{target_region}"'); self.send(f'load oar {flags} "{path}"')
        self.wait(r"Successfully loaded archive", 900, f"OAR load ({target_region})")
        m = re.findall(r"Loaded (\d+) scene objects", self.text()); log("OAR loaded:", f"[{target_region}]", path, f"({m[-1]} objects)" if m else "")
        time.sleep(3)

    def stop(self):
        try:
            if self.proc and self.proc.poll() is None:
                try:
                    self.send("quit")
                    self.proc.wait(30)
                except Exception:
                    self.proc.kill()
                    self.proc.wait(5)
        finally:
            if self.proc and self.proc.stdin and not self.proc.stdin.closed:
                try:
                    self.proc.stdin.close()
                except OSError:
                    pass
            if self._log_fp is not None:
                try:
                    self._log_fp.close()
                except OSError:
                    pass
                self._log_fp = None

def gradle(*args, env=None):
    return subprocess.call([os.path.join(ROOT, "gradlew"), "--no-daemon", "-Plinkpoint.jvmOnly=true", *args], cwd=ROOT, env=dict(os.environ, **(env or {})))

def oar_asset_ids(path, verified=False):
    """Ids of assets a .tgz/.oar actually contains (archives often omit assets they reference); cached next to the file."""
    out = path + ".ids"
    if os.path.exists(out):
        if os.path.getsize(out) == 0:
            os.remove(out)
        elif not verified and os.path.getmtime(out) < os.path.getmtime(path):
            os.remove(out)
    if not os.path.exists(out):
        log("indexing archive assets (once)"); ids = set()
        with tarfile.open(path, "r:gz") as t:
            for m in t:
                if m.name.startswith("assets/"): ids.add(os.path.basename(m.name).split("_")[0])
        tmp = out + ".part"
        try:
            with open(tmp, "w", encoding="utf-8") as f:
                f.write("\n".join(sorted(ids)))
            os.replace(tmp, out)
        except BaseException:
            if os.path.exists(tmp):
                try:
                    os.remove(tmp)
                except OSError:
                    pass
            raise
    return out

def prepare_big_oar(cache=None):
    """Download, SHA-256 verify, and build the .ids asset index for the big real-world OAR."""
    cache_dir = CACHE if cache is None else cache
    oar_path = download(
        resolve_big_oar_urls(),
        os.path.join(cache_dir, BIG_OAR_FILENAME),
        expected_sha256=BIG_OAR_SHA256,
        remediation=BIG_OAR_FAILURE_REMEDIATION,
    )
    ids_path = oar_asset_ids(oar_path, verified=True)
    log(f"big OAR ready: {oar_path} (index {ids_path})")
    return oar_path, ids_path

def prefetch_big_oar(cache=None):
    """Alias for prepare_big_oar() retained for --prefetch-big-oar callers."""
    return prepare_big_oar(cache=cache)

def build_arg_parser():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--tests", action="append", help="Gradle --tests pattern to run; may be repeated (default: stable OpenSim live suites)")
    ap.add_argument("--profile", choices=CANONICAL_WORKLOAD_PROFILES, help="run a deterministic self-contained OAR reference workload profile benchmark")
    ap.add_argument("--all-profiles", action="store_true", help="run all four canonical OAR reference workload profiles sequentially")
    ap.add_argument("--seed", type=int, default=DEFAULT_WORKLOAD_SEED, help=f"deterministic seed for workload OAR generation (default: {DEFAULT_WORKLOAD_SEED})")
    ap.add_argument("--report-dir", default=None, help="directory for JSON workload benchmark reports (default: <work>/reports)")
    ap.add_argument("--strict-budgets", action="store_true", help="enforce strict LiveLatencyBudgets (sets OPENSIM_BUDGET_MODE=strict for :core:liveTest)")
    ap.add_argument("--include-probes", action="store_true", help="include experimental simulator probes (such as MaterialIdsOpenSimLiveTest) and set OPENSIM_PROBE_MATERIALS=1")
    ap.add_argument("--no-tests", action="store_true", help="only boot and populate OpenSim (implies --keep), for poking at it by hand")
    ap.add_argument("--prepare-big-oar", action="store_true", help="download/verify the big real-world OAR and generate its .ids sidecar, then exit")
    ap.add_argument("--big", action="store_true")
    ap.add_argument("--prefetch-big-oar", action="store_true", help="download, SHA-256 verify, and index the big real-world OAR, then exit without starting OpenSim")
    ap.add_argument("--keep", action="store_true")
    ap.add_argument("--oar")
    ap.add_argument("--login-port", type=int, default=LOGIN_PORT, help=f"OpenSim HTTP login port (default: {LOGIN_PORT}, env OPENSIM_LOGIN_PORT)")
    ap.add_argument("--udp-port", type=int, default=UDP_PORT, help=f"Primary region UDP port (default: {UDP_PORT}, env OPENSIM_UDP_PORT)")
    ap.add_argument("--neighbour-udp-port", type=int, default=NEIGHBOUR_UDP, help=f"Neighbour region UDP port (default: {NEIGHBOUR_UDP}, env OPENSIM_NEIGHBOUR_UDP_PORT)")
    ap.add_argument("--meshes", default="1200")
    ap.add_argument("--textures", default="400")
    ap.add_argument("--sculpts", default="100")
    return ap

BUDGET_PASSTHROUGH_ENV_KEYS = (
    "OPENSIM_BUDGET_MODE",
    "OPENSIM_LATENCY_BUDGET_MODE",
    "OPENSIM_STRICT_BUDGETS",
)


def apply_budget_env(env, strict_budgets=False, source_env=None):
    """Apply budget mode environment variables to :core:liveTest, defaulting to strict unless overridden."""
    src = os.environ if source_env is None else source_env
    if strict_budgets:
        env["OPENSIM_BUDGET_MODE"] = "strict"
        env["OPENSIM_STRICT_BUDGETS"] = "1"
        return env
    for key in BUDGET_PASSTHROUGH_ENV_KEYS:
        val = src.get(key)
        if val is not None and str(val).strip():
            env[key] = str(val).strip()
    if not any(k in env for k in BUDGET_PASSTHROUGH_ENV_KEYS):
        env["OPENSIM_BUDGET_MODE"] = "strict"
    return env


def run_workload_profile(profile_name, args, work_dir=None):
    spec = resolve_profile_spec(profile_name, udp_port=args.udp_port, neighbour_udp=args.neighbour_udp_port)
    extra_ports = [r["udp_port"] for r in spec["regions"][2:]]
    validate_ports(args.login_port, args.udp_port, args.neighbour_udp_port, extra_udp_ports=extra_ports)
    target_work = work_dir or WORK
    shutil.rmtree(target_work, ignore_errors=True)
    os.makedirs(target_work, exist_ok=True)
    report_dir = args.report_dir or os.path.join(WORK, "reports")
    os.makedirs(report_dir, exist_ok=True)
    report_path = os.path.join(report_dir, f"{profile_name}.json")

    region_oars = []
    for r in spec["regions"]:
        oar_path = os.path.join(target_work, f"linkpoint-{profile_name}-r{r['region_index']}.oar")
        oar_args = f"--profile {profile_name} --seed {args.seed} --region-index {r['region_index']} --output {oar_path}"
        if gradle("-q", ":mockgrid:runOar", f"--args={oar_args}") != 0:
            sys.exit(f"could not build workload OAR for profile {profile_name} (region {r['name']})")
        region_oars.append((r, oar_path))

    sim = OpenSim(
        work=target_work,
        cache=CACHE,
        login_port=args.login_port,
        udp_port=args.udp_port,
        neighbour_udp=args.neighbour_udp_port,
        regions=spec["regions"],
        accounts=spec["accounts"],
    )
    sim.configure()
    rc = 1
    primary_user, primary_pass, _ = spec["accounts"][0]
    env = {
        "OPENSIM_LOGIN_URL": f"http://127.0.0.1:{args.login_port}/",
        "OPENSIM_USER": primary_user,
        "OPENSIM_PASSWORD": primary_pass,
        "OPENSIM_REGION": spec["regions"][0]["name"],
        "OPENSIM_PROFILES": "1",
        "OPENSIM_HOME": "1",
        "OPENSIM_WORKLOAD_PROFILE": profile_name,
        "OPENSIM_WORKLOAD_SEED": str(args.seed),
        "OPENSIM_WORKLOAD_REPORT": report_path,
        "OPENSIM_REGIONS": ",".join(r["name"] for r in spec["regions"]),
        "OPENSIM_ACCOUNTS": ";".join(f"{u}:{p}" for u, p, _ in spec["accounts"]),
    }
    if len(spec["regions"]) > 1:
        env["OPENSIM_NEIGHBOUR"] = spec["regions"][1]["name"]
    if len(spec["accounts"]) > 1:
        env["OPENSIM_USER2"] = spec["accounts"][1][0]
        env["OPENSIM_PASSWORD2"] = spec["accounts"][1][1]
    apply_budget_env(env, strict_budgets=getattr(args, "strict_budgets", False))

    try:
        sim.boot()
        for r, oar_path in region_oars:
            sim.load_oar(oar_path, merge=False, region=r["name"])
        if args.no_tests:
            rc = 0
        else:
            rc = gradle(":core:liveTest", "--rerun", "--tests", WORKLOAD_BENCHMARK_TEST, "-i", env=env)
    finally:
        if args.keep or args.no_tests:
            log(f"leaving OpenSim running ({profile_name}): login http://127.0.0.1:{args.login_port}/  user '{primary_user}' / '{primary_pass}'  log {sim.logfile}")
        else:
            sim.stop()

    report_data = None
    if os.path.isfile(report_path):
        with open(report_path, encoding="utf-8") as fh:
            report_data = json.load(fh)
        log(f"workload report ({profile_name}) -> {report_path}")
        print(json.dumps(report_data, indent=2), flush=True)
    log(f"PROFILE {profile_name}:", "PASS" if rc == 0 else "FAIL")
    return rc, report_path, report_data

def main(argv=None):
    a = build_arg_parser().parse_args(argv)
    if a.prepare_big_oar:
        prepare_big_oar()
        return 0
    if a.prefetch_big_oar:
        prefetch_big_oar(cache=CACHE)
        return 0
    if a.profile and a.all_profiles:
        sys.exit("cannot combine --profile and --all-profiles")
    validate_ports(a.login_port, a.udp_port, a.neighbour_udp_port)
    need("dotnet", ".NET 8 runtime, e.g. apt-get install -y dotnet-sdk-8.0"); need("java", "JDK 17+")
    if sys.platform.startswith("linux"):
        if subprocess.run("PATH=$PATH:/usr/sbin ldconfig -p | grep -q gdiplus", shell=True).returncode != 0:
            sys.exit("missing libgdiplus (apt-get install -y libgdiplus); OpenSim cannot start without it")
    if a.profile:
        rc, _, _ = run_workload_profile(a.profile, a)
        sys.exit(rc)
    if a.all_profiles:
        report_dir = a.report_dir or os.path.join(WORK, "reports")
        os.makedirs(report_dir, exist_ok=True)
        summary = {"seed": a.seed, "profiles": {}}
        overall_rc = 0
        for profile_name in CANONICAL_WORKLOAD_PROFILES:
            rc, report_path, report_data = run_workload_profile(
                profile_name,
                a,
                work_dir=os.path.join(WORK, f"profile-{profile_name}"),
            )
            summary["profiles"][profile_name] = {
                "status": "PASS" if rc == 0 else "FAIL",
                "report_path": report_path,
                "metrics": report_data,
            }
            if rc != 0:
                overall_rc = rc
        summary_path = os.path.join(report_dir, "summary.json")
        with open(summary_path, "w", encoding="utf-8") as fh:
            json.dump(summary, fh, indent=2)
            fh.write("\n")
        log(f"combined workload summary -> {summary_path}")
        log("RESULT:", "PASS" if overall_rc == 0 else "FAIL")
        sys.exit(overall_rc)
    shutil.rmtree(WORK, ignore_errors=True); os.makedirs(WORK)
    gen = os.path.join(WORK, "linkpoint-test.oar")
    if gradle("-q", ":mockgrid:runOar", f"--args={gen}") != 0: sys.exit("could not build the test OAR")
    sim = OpenSim(work=WORK, cache=CACHE, login_port=a.login_port, udp_port=a.udp_port, neighbour_udp=a.neighbour_udp_port)
    sim.configure(); rc = 1
    selected_tests, enable_material_probe = resolve_test_selection(a.tests, a.include_probes)
    env = {
        "OPENSIM_LOGIN_URL": f"http://127.0.0.1:{a.login_port}/",
        "OPENSIM_USER": USER,
        "OPENSIM_PASSWORD": PASSWORD,
        "OPENSIM_REGION": REGION,
        "OPENSIM_NEIGHBOUR": NEIGHBOUR,
        "OPENSIM_PROFILES": "1",
        "OPENSIM_HOME": "1",
        "OPENSIM_USER2": USER2,
        "OPENSIM_PASSWORD2": PASSWORD2,
    }
    if enable_material_probe:
        env["OPENSIM_PROBE_MATERIALS"] = "1"
    apply_budget_env(env, strict_budgets=getattr(a, "strict_budgets", False))
    try:
        sim.boot(); sim.load_oar(gen, merge=True)
        rc = 0 if a.no_tests else gradle(":core:liveTest", "--rerun", *[x for t in selected_tests for x in ("--tests", t)], "-i", env=env)  # prints LIVE lines
        big = a.oar
        big_verified = False
        if a.big and not big:
            big = download(
                resolve_big_oar_urls(),
                os.path.join(CACHE, BIG_OAR_FILENAME),
                expected_sha256=BIG_OAR_SHA256,
                remediation=BIG_OAR_FAILURE_REMEDIATION,
            )
            big_verified = True
        if big and rc == 0:
            sim.load_oar(big, merge=False)
            ids = oar_asset_ids(big, verified=big_verified) if big.endswith((".tgz", ".gz", ".oar")) else None
            e2 = dict(env, OPENSIM_BIG="1", MESHES=a.meshes, TEXTURES=a.textures, SCULPTS=a.sculpts, **({"OPENSIM_ASSET_IDS": ids} if ids else {}))
            rc = gradle(":core:liveTest", "--rerun", "--tests", "app.linkpoint.core.OpenSimLiveTest.realWorldContentSummary", "-i", env=e2)
    finally:
        if a.keep or a.no_tests: log(f"leaving OpenSim running: login http://127.0.0.1:{a.login_port}/  user '{USER}' / '{PASSWORD}'  log {sim.logfile}")
        else: sim.stop()
    log("RESULT:", "PASS" if rc == 0 else "FAIL"); sys.exit(rc)

if __name__ == "__main__": main()
