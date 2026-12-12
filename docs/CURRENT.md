# Current source snapshot

This snapshot synchronizes the v176 working sources, including the companion
app sysui修复 1.4. The SystemUI APK last changed in v173; v174–v176 changed the
installer and companion app. A clean v177 SystemUI rebuild was byte-identical
to v173:

```text
3cc544cd7774b0e350874c86f21ff19dab4bd031afbaf7a7ed313b4686cad3cf
```

The v177 number was used for a rebuild check and is not a new feature release.

The current SystemUI provides glass, Google and stock panel modes; soft-glass
geometry with RGB dispersion; brightness/volume water surfaces driven by motion,
dragging and value changes; hidden-panel cache/listener cleanup; faster W4 glass
sampling; and one-time five-second stock-mode exit instructions.

All 116 runtime Java files and five compile-stub Java files are synchronized.
`config/patch-classes.txt` determines which runtime files replace base bytecode.
The root build uses the existing repository's `src/main/java/` layout.

`sysui-fix/` contains the companion Kotlin sources, Gradle wrapper, installer,
boot scripts, activation tool and current packer. The runtime logic is preserved;
the packer's local file paths are adapted to this repository. W4 skips the
companion; W5 verifies a current boot/process/APK proof before mounting the APK,
with pending files and rollback on failure. It does not ship services.jar.

The adapted repository build passed compilation, R8, original-certificate
verification, ZIP alignment and glass regression checks. Its APK matches the
hash above. The water solver passed 3,636 assertions. The companion passed
`assembleDebug` and `lintDebug` with JDK 21; its APK matches the existing 1.4
release hash `4000dfcf25143cdc97a8da29de26c51e12a4776aa0cd9763a7e244e2766b69cd`.
The repository-relative module packer also completed, including certificate,
payload and ZIP validation. These local outputs are ignored by Git.

Nothing was flashed for this synchronization. No new device rendering, battery
or W5 reboot validation is implied by these checks.

The earlier `rebuild/`, `analysis/` and `dist/` trees remain in history and in the
checkout for reference. Their old scripts and artifacts are not the current
release pipeline. New private inputs, signing keys, local SDK settings, outputs,
caches, screenshots and device logs are excluded from this synchronization.
