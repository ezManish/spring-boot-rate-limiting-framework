import base64
import contextlib
import json
import os
import subprocess as sp
import time
import urllib.error
import urllib.request as u


def cmd(*args):
    return sp.check_output(list(map(str, args)), text=True, timeout=20).strip()


def http(port, path, ip="203.0.113.5", method="GET", body=None, etag=None):
    h = {"X-Forwarded-For": ip}
    if path.startswith("/trafficcontrol/"):
        h["Authorization"] = (
            "Basic " + base64.b64encode(os.environ["QA_ADMIN"].encode()).decode()
        )
    if etag:
        h["If-Match"] = etag
    if body is not None:
        h["Content-Type"] = "application/json"
    r = u.Request(
        f"http://127.0.0.1:{port}{path}",
        data=json.dumps(body).encode() if body is not None else None,
        method=method,
        headers=h,
    )
    try:
        resp = u.urlopen(r, timeout=15)
    except urllib.error.HTTPError as e:
        resp = e
    with resp:
        return resp.status, resp.headers, resp.read().decode()


def status(*a, **k):
    return http(*a, **k)[0]


@contextlib.contextmanager
def app(port, profile, *extras):
    args = [
        "java",
        "-Xmx220m",
        "-XX:ActiveProcessorCount=4",
        "-XX:MaxDirectMemorySize=96m",
    ]
    args += [
        "-jar",
        os.environ["QA_JAR"],
        "--server.address=127.0.0.1",
        "--server.port=" + str(port),
        "--spring.profiles.active=" + profile,
        "--logging.level.io.github.ezmanish.trafficcontrol=WARN",
        *extras,
    ]
    with open(str(port) + ".log", "w") as log:
        p = sp.Popen(args, stdout=log, stderr=sp.STDOUT)
        try:
            for _ in range(120):
                if p.poll() is not None:
                    raise ValueError("app exited " + str(port))
                try:
                    if status(port, "/actuator/health") in (200, 503):
                        break
                except OSError:
                    pass
                time.sleep(0.25)
            else:
                raise TimeoutError(port)
            print("started", port, profile, p.pid, flush=True)
            yield p
        finally:
            if p.poll() is None:
                p.terminate()
            try:
                p.wait(10)
            except sp.TimeoutExpired:
                p.kill()
                p.wait()
