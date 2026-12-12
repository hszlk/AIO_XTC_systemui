# Current source

Read `README.md` and `docs/CURRENT.md` before changing the project. The existing
`rebuild/` tree and `docs/archive/README-v82.md` describe the older pipeline.

- `src/main/java/` is the current SystemUI source; `src/compile-stubs/` contains
  compile-time hidden API stubs. Only the top-level classes listed in
  `config/patch-classes.txt` replace entries in the local base JAR. Add a changed
  class to that list before expecting it in the APK.
- Manifest and resources come from `inputs/XTCSystemUI-v148.apk`. A Java change
  does not change those resources. W4 (SDK 27) and W5 (SDK 30) share one APK;
  preserve their separate gesture and capture paths.
- Preserve the accepted soft-glass geometry with RGB dispersion, the damped
  water animation, Google/stock modes, and hidden-panel cleanup. The first stock
  selection shows its exit instructions for five seconds; long-press the auto
  brightness icon to reopen settings.
- `build.ps1` builds the SystemUI APK. `sysui-fix/` contains the separate Gradle
  companion app, current module scripts and module packer. W4 skips the companion;
  W5 keeps the per-boot activation proof, pending APK and failure rollback.
- Do not replace the current module packer with the old `rebuild/` scripts or
  restore a services.jar payload. Do not infer activation from an old proof or
  from the diagnostic-only injected marker.
- Keep keys, credentials, local inputs, outputs, caches and device logs out of
  Git. Existing installations need their original signing identity.
- Run the relevant build and regressions. Distinguish desktop checks, hot
  updates and reboot tests; name the device actually tested. A desktop check
  does not establish rendering, battery use or successful reboot activation.
- Keep the repository's AGPL-3.0 license and existing history.
