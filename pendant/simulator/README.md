# Orbital pendant simulator

Speaks `pendant/PROTOCOL.md`.

TCP mode (no Bluetooth radio required):

```bash
python3 pendant/simulator/orbital_pendant_sim.py --port 17801
```

The Android module unit test `SimulatorProtocolTest` starts this process and
reads mic packets through `TcpPendantTransport`.

If the host has a BLE adapter and a peripheral stack, the same payloads can be
advertised later. This VM has no Bluetooth radio, so TCP is the simulator path
used for tests.
