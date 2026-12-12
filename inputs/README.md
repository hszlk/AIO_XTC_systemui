# Local build inputs

Input binaries are not committed. Place the locally retained files here;
`manifest.json` records their byte sizes and SHA-256 hashes.

| File | Purpose |
| --- | --- |
| `XTCSystemUI-v148.apk` | Resources, manifest and original signing-certificate reference |
| `classes-v148.jar` | Base bytecode, overwritten only for listed patch classes |
| `hidden-api-stubs.jar` | Compile-time hidden Android APIs |
| `deps/*.jar`, `deps/*.aar` | Fixed build dependencies |
| `module-template-v157.zip` | Local template for the separate module packer; unused by the APK build |

Dependency versions: Lottie 3.6.1, AndroidX core 1.3.2, collection 1.1.0,
annotation 1.2.0, Okio 1.17.4, JSR-305 3.0.2 and animal-sniffer annotations 1.19.

Keep the matching SystemUI private keystore locally under `signing/`, or pass
its path with `-Keystore`. The companion's local key belongs at
`sysui-fix/app/debug.keystore`. Neither keys nor local credentials are included.
