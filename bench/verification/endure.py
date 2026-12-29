import os
import subprocess as sp
from pathlib import Path

from common import app, cmd, http

folder = Path(__file__).resolve().parent
cid = cmd(
    "docker",
    "run",
    "--rm",
    "-d",
    "--network",
    "host",
    "--label",
    "tc.perf=soak18200",
    "--name",
    "tc-perf-soak",
    "redis:7",
    "redis-server",
    "--bind",
    "127.0.0.1",
    "--port",
    "16380",
    "--maxmemory",
    "96mb",
    "--save",
    "",
)
try:
    with app(
        18200,
        "redis",
        "--trafficcontrol.redis.url=redis://127.0.0.1:16380",
        "--spring.threads.virtual.enabled=true",
        "--trafficcontrol.redis.namespace=soak18200",
    ) as p:
        print(http(18200, "/api/alg/token-bucket")[:1])
        with open("results/endurance.jsonl", "x") as out:
            sp.run(
                ["python", folder / "endurance.py"],
                env=dict(os.environ, QA_PID=str(p.pid)),
                stdout=out,
                check=True,
                timeout=7300,
            )
finally:
    print(cmd("docker", "stop", cid))
