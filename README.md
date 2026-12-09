# MCC Packet Recorder

Fabric mod for Minecraft 26.3. Records every packet of your MCC Island sessions to a file. Other servers are not recorded.

## Use

1. Download the jar from [Releases](../../releases) and put it in your `mods` folder (needs Fabric Loader, no Fabric API).
2. Play on MCC Island.
3. Recordings land in `packet-recordings/` in your game folder. Send those `.jsonl.gz` files as they are.

## Privacy

No IP addresses, login tokens or cookies are recorded. Your username, UUID and chat are, since the server sees them.
The mod only writes files locally and sends nothing anywhere.

## Build / verify

With JDK 25: `./gradlew build` (Windows: `gradlew.bat build`), jar in `build/libs/`.

Builds are reproducible: building a release's tag gives a jar with the same SHA-256 as in the release notes.
Releases are also signed by GitHub: `gh attestation verify <jar> --repo Raydnde/mcc-packet-recorder`.
