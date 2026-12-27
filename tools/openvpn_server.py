"""A real OpenVPN server for core's RenewalTest. On Linux, without root:

    python3 tools/openvpn_server.py <folder> <port> [more options for OpenVPN]

It lives in a network of its own, and a relay makes it reachable from outside. The folder gets its
certificates, of which the test needs ca.pem. The test wants two servers:

    python3 tools/openvpn_server.py /tmp/a 11951 --data-ciphers AES-256-GCM --reneg-sec 10
    python3 tools/openvpn_server.py /tmp/a 11952 --data-ciphers AES-128-CBC --auth SHA1
    ./gradlew :core:test -Pvpnca=/tmp/a/ca.pem

OPENVPN names the program if it is not installed.
"""
import ctypes
import os
import socket
import subprocess
import sys
import threading
from pathlib import Path


def certificates(folder: Path) -> None:
    if (folder / "server.pem").exists():
        return
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "use").write_text("extendedKeyUsage=serverAuth\nkeyUsage=digitalSignature,keyEncipherment\n")
    new = ["openssl", "req", "-newkey", "rsa:2048", "-nodes"]
    for command in ([*new, "-x509", "-keyout", "ca.key", "-out", "ca.pem", "-days", "5", "-subj", "/CN=TestCA"],
                    [*new, "-keyout", "server.key", "-out", "server.csr", "-subj", "/CN=server1"],
                    ["openssl", "x509", "-req", "-in", "server.csr", "-CA", "ca.pem", "-CAkey", "ca.key",
                     "-CAcreateserial", "-out", "server.pem", "-days", "5", "-extfile", "use"]):
        subprocess.run(command, cwd=folder, check=True, stderr=subprocess.DEVNULL)


def own_network() -> None:
    """Become root in a network that only this program has."""
    user, group = os.getuid(), os.getgid()
    if ctypes.CDLL(None, use_errno=True).unshare(0x10000000 | 0x40000000):
        raise OSError(ctypes.get_errno(), "no network of our own")
    for name, text in (("setgroups", "deny"), ("uid_map", f"0 {user} 1"), ("gid_map", f"0 {group} 1")):
        Path("/proc/self", name).write_text(text)
    subprocess.run(["ip", "link", "set", "lo", "up"], check=True)


def pipe(source: socket.socket, target: socket.socket) -> None:
    try:
        while data := source.recv(65536):
            target.sendall(data)
    except OSError:
        pass
    for end in (source, target):
        try:
            end.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass


def relay(listener: socket.socket) -> None:
    while True:
        outside = listener.accept()[0]
        inside = socket.create_connection(("127.0.0.1", 1194))
        for ends in ((outside, inside), (inside, outside)):
            threading.Thread(target=pipe, args=ends, daemon=True).start()


def main(folder: Path, port: int, more: list[str]) -> None:
    certificates(folder)
    listener = socket.create_server(("0.0.0.0", port))  # Still in the usual network.
    own_network()
    threading.Thread(target=relay, args=(listener,), daemon=True).start()
    subprocess.run([
        os.environ.get("OPENVPN", "openvpn"), "--dev", "tun", "--proto", "tcp-server", "--port", "1194",
        "--local", "127.0.0.1", "--server", "10.8.0.0", "255.255.255.0", "--topology", "subnet",
        "--ca", "ca.pem", "--cert", "server.pem", "--key", "server.key", "--dh", "none",
        "--verify-client-cert", "none", "--username-as-common-name", "--duplicate-cn", "--script-security", "3",
        "--auth-user-pass-verify", "/bin/true", "via-env", "--keepalive", "3", "15", *more], cwd=folder, check=True)


main(Path(sys.argv[1]).resolve(), int(sys.argv[2]), sys.argv[3:])
