#!/usr/bin/env python3
"""
End-to-end test: two ground stations tracking one satellite (instance pus-frames-2gs).

The simulator sends every TM frame to both stations and accepts TC frames from both
(see etc/yamcs.pus-frames-2gs.yaml).

TM de-duplication (tm_realtime has deduplicate: true):
  1. both TM links receive frames; the packet subscription sees each packet once;
     the copies dropped show up as duplicateCount on the links
  2. with station A disabled, telemetry keeps flowing through station B

Active-TC gate (both TC links have tcActiveGate: true):
  3. nothing active -> a command fails with "no active TC link"
  4. activate A -> the command goes through A and completes on board
  5. activate B -> A is deactivated in the same call; the next command goes through B and
     completes on board (the simulator logs "TC uplink moved from port 10118 to port 10128")

Run the example first, then this script (exit code 0 = pass):
  ./run-example.sh pus-frames
  python3 examples/pus-frames/tests/test-two-stations.py
"""

import sys
import threading
import time

import requests
from yamcs.client import YamcsClient

ADDRESS = "localhost:8090"
API = f"http://{ADDRESS}/api"
INSTANCE = "pus-frames-2gs"
TM_A, TM_B = "STATION_A_TM", "STATION_B_TM"
TC_A, TC_B = "STATION_A_TC", "STATION_B_TC"
COMMAND = "/PUS17/ARE_YOU_ALIVE"
NO_ACTIVE_TC_LINK = "no active TC link"

failures = []


def check(condition, message):
    print(("  ok    " if condition else "  FAIL  ") + message)
    if not condition:
        failures.append(message)


def link(name):
    """Link info as JSON. Read over REST: the Python client's protos lack tcActive and duplicateCount."""
    r = requests.get(f"{API}/links/{INSTANCE}/{name}", timeout=10)
    r.raise_for_status()
    return r.json()


def count(info, field):
    # int64 fields are strings in protobuf JSON; absent means 0
    return int(info.get(field, 0))


def post(name, verb):
    r = requests.post(f"{API}/links/{INSTANCE}/{name}:{verb}", timeout=10)
    r.raise_for_status()
    return r.json()


def wait_for_tm(timeout=90):
    """Wait until both TM links have received frames."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            if count(link(TM_A), "dataInCount") > 0 and count(link(TM_B), "dataInCount") > 0:
                return True
        except requests.RequestException:
            pass
        time.sleep(1)
    return False


def collect_packets(processor, seconds):
    packets = []
    lock = threading.Lock()

    def on_packet(packet):
        with lock:
            packets.append((packet.link, bytes(packet.binary)))

    subscription = processor.create_packet_subscription(on_packet, stream="tm_realtime")
    time.sleep(seconds)
    subscription.cancel()
    with lock:
        return list(packets)


def issue(conn):
    command = conn.issue(COMMAND)
    try:
        command.await_complete(timeout=15)
    except TimeoutError:
        pass
    return command


def sent_message(command):
    ack = command.acknowledgments.get("Acknowledge_Sent")
    return (ack.message or "") if ack else ""


def test_tm_deduplication(processor):
    print("TM de-duplication")
    before_a, before_b = link(TM_A), link(TM_B)
    packets = collect_packets(processor, 10)
    after_a, after_b = link(TM_A), link(TM_B)

    check(len(packets) > 0, f"packets received ({len(packets)})")
    binaries = [b for _, b in packets]
    check(len(binaries) == len(set(binaries)),
          f"each packet delivered once ({len(binaries) - len(set(binaries))} repeats)")
    check(count(after_a, "dataInCount") > count(before_a, "dataInCount"), "station A received frames")
    check(count(after_b, "dataInCount") > count(before_b, "dataInCount"), "station B received frames")
    check("duplicateCount" in after_a and "duplicateCount" in after_b, "both TM links report duplicateCount")
    dropped = (count(after_a, "duplicateCount") - count(before_a, "duplicateCount")
               + count(after_b, "duplicateCount") - count(before_b, "duplicateCount"))
    check(dropped > 0, f"copies dropped as duplicates ({dropped})")

    print("TM with station A down")
    post(TM_A, "disable")
    try:
        time.sleep(1)
        packets = collect_packets(processor, 5)
        check(len(packets) > 0, f"telemetry keeps flowing ({len(packets)} packets)")
        # packets carry the name of the virtual-channel sublink, e.g. STATION_B_TM.vc0
        check(all(source.startswith(TM_B) for source, _ in packets), "all packets came through station B")
    finally:
        post(TM_A, "enable")


def test_tc_gate(processor):
    print("Active-TC gate")
    conn = processor.create_command_connection()
    for name in (TC_A, TC_B):
        info = post(name, "deactivateTc")
        check(info.get("tcActiveGate") is True, f"{name} is gated")

    command = issue(conn)
    check(not command.is_success(), "command fails with no active TC link")
    check(NO_ACTIVE_TC_LINK in sent_message(command), f"reason is '{NO_ACTIVE_TC_LINK}' ({sent_message(command)!r})")

    for active, inactive in ((TC_A, TC_B), (TC_B, TC_A)):
        out_active = count(link(active), "dataOutCount")
        out_inactive = count(link(inactive), "dataOutCount")
        post(active, "activateTc")
        check(link(active).get("tcActive") is True, f"{active} active")
        check(link(inactive).get("tcActive") is False, f"{inactive} deactivated by the same call")

        command = issue(conn)
        check(command.is_success(), f"command through {active} completes on board ({command.error})")
        check(count(link(active), "dataOutCount") == out_active + 1, f"{active} sent it")
        check(count(link(inactive), "dataOutCount") == out_inactive, f"{inactive} sent nothing")

    for name in (TC_A, TC_B):
        post(name, "deactivateTc")


def main():
    client = YamcsClient(ADDRESS)
    print(f"Waiting for telemetry on both stations of {INSTANCE}")
    if not wait_for_tm():
        print("FAIL: no frames on both TM links; is the pus-frames example running?")
        return 1
    processor = client.get_processor(INSTANCE, "realtime")
    test_tm_deduplication(processor)
    test_tc_gate(processor)
    client.close()

    if failures:
        print(f"\n{len(failures)} check(s) failed")
        return 1
    print("\nAll checks passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
