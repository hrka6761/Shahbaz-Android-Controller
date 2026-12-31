# Shahbaz Android Controller

Official Android companion application for the Shahbaz Flight Controller.

## Project status

This repository was empty when the T9.2 software work began. The controller app is being reconstructed from the approved firmware/PRD contracts rather than relying on undocumented binaries or stale references to earlier commits.

The Android application must use:
- MAVLink 2 common messages over authenticated DTLS 1.2.
- The same provisioned WPA2 passphrase bytes as the DTLS PSK; do not ask for a second password.
- The approved DHE-PSK / AES-128-GCM / SHA-256 cipher suite.
- An explicit control-owner claim. A second authenticated phone may observe but must not send accepted control commands.
- Explicit validity/freshness for all telemetry. Invalid or missing samples must never be displayed as live values.
- Signal states Good, Weak, Critical and Unknown. Critical RSSI is a warning only and must not automatically issue a landing command.

The v1 UI is required to show relative altitude, flight time, connection state, signal quality and validity-aware sensor readings. Battery monitoring is outside v1 scope.

## Development

The app is built with Kotlin and Jetpack Compose. Unit tests cover state reduction and presentation rules. Hardware interoperability, two-phone ownership, range, latency, RSSI and body LED behavior are validated separately using the documented no-propeller HIL procedure; software tests do not claim these physical results.

See the task-specific pull requests and docs/ in the firmware repository for acceptance criteria.
