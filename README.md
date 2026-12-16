# Modem Studio

**Modem Studio** is an open-source, root-powered Qualcomm modem profile (`QMI_PDC` / `QMI_NAS` / `QMI_DMS`) explorer, analyzer, comparator, switcher, and live radio/call diagnostics app built for rooted Android devices (`KernelSU`, `Magisk`, `APatch`).

Developed by **ziadzero** ([github.com/Ziadzero0](https://github.com/Ziadzero0)).

> [!IMPORTANT]
> **Safety Guarantees (v1)**
> - Operates strictly on **official, RSA-signed MBN profiles already present on your device/modem**.
> - **Read + Select + Activate only**: `Modem Studio` never calls `DELETE_CONFIG`, `DEACTIVATE_CONFIG`, `RESET`, unsigned `LOAD_CONFIG`, or raw EFS/NV writes.
> - Automatically snapshots your initial active SIM profiles so you can restore your original profile in one tap.

## Architecture (v1.3.0)

- **`native/qmi_helper.c`** — Standalone ARM64 C99 engine bundled as `libqmi_helper.so` (`jniLibs/arm64-v8a/`). Communicates directly with Qualcomm `QMI_DMS` (`0x02` physical HW LTE/NR5G bands), `QMI_NAS` (`0x03` system selection, EN-DC, active RF band/EARFCN, LTE Carrier Aggregation, and live LTE/NR5G signal metrics), and `QMI_PDC` (`0x24` active/list/switch) over Linux `AF_QIPCRTR` (`42`) sockets, plus native in-process `scan-mbns` discovery, and outputs structured JSON. Zero external dependencies (Bionic `libc.so` only).
- **`app/.../data/`** — Warm persistent & isolated `su` execution (`RootShell`), typed QMI bridge (`QmiGateway` / `QmiEngine`), read-only binary MCFG parser (`McfgParser`), native-accelerated MBN scanner (`MbnLocator`), per-SIM backup snapshots (`BackupStore`), pinned/auto-apply preferences (`ProfilePrefsStore`), once-per-boot auto-apply (`AutoApplyCoordinator`, `BootCompletedReceiver`, `BootAutoApplyJobService`), and fast live telephony/CA/codec diagnostics (`LiveDiagnostics`).
- **`app/.../domain/`** — Pure-Kotlin business logic with precomputed profile search/formatting caches (`EnrichedProfile`), carrier/country formatting (`ProfileFormatter`), filtering & pin-aware sorting (`ProfileFilterEngine`), structured MBN comparison (`ProfileDiffEngine`), and minimal compatibility checks (`AdvisorEngine`).
- **`app/.../ui/`** — Smooth Material You Jetpack Compose UI (`ModemStudioTheme`, `ModemStudioViewModel`, `ModemStudioApp`) with lifecycle-aware foreground live auto-updates, 4 focused tabs (`Home`, `Profiles`, `Compare`, `Signal`), long-press profile actions (pin to top & per-SIM boot auto-apply), live Carrier Aggregation (`PCC` + `SCC`) breakdown, `QMI_DMS` hardware bands vs `QMI_NAS` preferences, and lazy EFS/NV technical inspection.

## Building the Native Engine

```bash
bash native/build.sh
```

This compiles `native/qmi_helper.c` with `-march=armv8-a` into `app/src/main/jniLibs/arm64-v8a/libqmi_helper.so` and strips host rpaths so Android runs it cleanly inside any root context.

### CLI Usage (`libqmi_helper.so`, root required)

```text
libqmi_helper.so probe
libqmi_helper.so dms
libqmi_helper.so active
libqmi_helper.so list
libqmi_helper.so nas
libqmi_helper.so telemetry
libqmi_helper.so scan-mbns
libqmi_helper.so switch <sub:0|1> <hex_id>
```

## License

MIT License — see [LICENSE](LICENSE).
