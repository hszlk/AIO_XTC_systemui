#requires -Version 7.0
[CmdletBinding()]
param(
    [ValidateRange(157, 2147483647)][int]$Version = 176,
    [string]$AndroidSdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME }
        elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT }
        else { "$env:LOCALAPPDATA/Android/Sdk" }),
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Keystore = "$PSScriptRoot/signing/XTCSystemUI.keystore",
    [string]$Python = 'py'
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$inputDir = "$root/inputs"
$resourceApk = "$inputDir/XTCSystemUI-v148.apk"
$baseJar = "$inputDir/classes-v148.jar"
$stubs = "$inputDir/hidden-api-stubs.jar"
$android = "$AndroidSdk/platforms/android-30/android.jar"
$r8 = "$AndroidSdk/build-tools/36.0.0/lib/d8.jar"
$tools = "$AndroidSdk/build-tools/30.0.3"
$java = if ($JavaHome) { "$JavaHome/bin/java.exe" } else { (Get-Command java.exe).Source }
$javac = if ($JavaHome) { "$JavaHome/bin/javac.exe" } else { (Get-Command javac.exe).Source }
$keystorePath = (Resolve-Path -LiteralPath $Keystore).Path
$signer = "$tools/lib/apksigner.jar"

function Check($stage) {
    if ($LASTEXITCODE -ne 0) { throw "$stage failed (exit $LASTEXITCODE)" }
}
function InputFile([string]$path) {
    if (!(Test-Path -LiteralPath $path -PathType Leaf)) { throw "Missing input: $path" }
    $path
}
function AarClasses($aar, $name) {
    $zip = [IO.Compression.ZipFile]::OpenRead($aar)
    $file = "$obj/$name.jar"
    try { [IO.Compression.ZipFileExtensions]::ExtractToFile($zip.GetEntry('classes.jar'), $file, $true) }
    finally { $zip.Dispose() }
    $file
}
function IncludeClasses($target, $file, $pattern, $exclude = '(?!)') {
    $zip = [IO.Compression.ZipFile]::OpenRead($file)
    try {
        foreach ($entry in $zip.Entries) {
            $name = $entry.FullName
            if ($name -cnotmatch $pattern -or $name -cmatch $exclude) { continue }
            if ($target.GetEntry($name)) { throw "Duplicate class: $name" }
            $source = $entry.Open()
            $dest = $target.CreateEntry($name).Open()
            try { $source.CopyTo($dest) }
            finally { $dest.Dispose(); $source.Dispose() }
        }
    } finally { $zip.Dispose() }
}
function Certificate($file) {
    $details = & $java -jar $signer verify --print-certs $file
    Check "verify $file"
    ($details | Select-String -Pattern '^Signer #1 certificate SHA-256 digest:').Line
}

foreach ($file in $java, $javac, $android, $r8, "$tools/zipalign.exe", $signer, $resourceApk,
    $baseJar, $stubs) {
    $null = InputFile $file
}
$null = Get-Command $Python
$obj = "$root/build/v$Version-" + [guid]::NewGuid().ToString('N').Substring(0,8)
$output = "$root/outputs"
$patch = "$obj/patch"
New-Item -ItemType Directory -Force "$obj/dex", $patch, $output | Out-Null

$deps = "$inputDir/deps"
$lottie = AarClasses (InputFile "$deps/lottie-3.6.1.aar") lottie
$core = AarClasses (InputFile "$deps/core-1.3.2.aar") core
$okio = InputFile "$deps/okio-1.17.4.jar"
$collection = InputFile "$deps/collection-1.1.0.jar"
$annotation = InputFile "$deps/annotation-1.2.0.jar"
$jsr305 = InputFile "$deps/jsr305-3.0.2.jar"
$animalSniffer = InputFile "$deps/animal-sniffer-annotations-1.19.jar"
$names = @(Get-Content -LiteralPath "$root/config/patch-classes.txt" |
    ForEach-Object { $_.Trim() } | Where-Object { $_ -and !$_.StartsWith('#') })
if (!$names.Count -or @($names | Sort-Object -Unique).Count -ne $names.Count) {
    throw 'Invalid or duplicate patch class list'
}
$sources = @($names | ForEach-Object { InputFile "$root/src/main/java/$_.java" })
$classes = "$obj/classes.jar"
Copy-Item -LiteralPath $baseJar -Destination $classes
& $javac --release 8 -encoding UTF-8 -cp "$stubs;$android;$classes;$lottie;$annotation" -d $patch @sources
Check javac
$jar = [IO.Compression.ZipFile]::Open($classes, 'Update')
try {
    foreach ($entry in @($jar.Entries)) {
        if ($entry.FullName.EndsWith('.class') -and
            $names -ccontains ($entry.FullName.Substring(0, $entry.FullName.Length - 6).Split('$')[0])) {
            $entry.Delete()
        }
    }
    foreach ($class in Get-ChildItem -LiteralPath $patch -Recurse -Filter '*.class' | Sort-Object FullName) {
        $name = $class.FullName.Substring($patch.Length + 1).Replace('\', '/')
        if (![IO.Compression.ZipFileExtensions]::CreateEntryFromFile($jar, $class.FullName, $name)) {
            throw "Failed to add $name"
        }
    }
    IncludeClasses $jar $lottie '^com/airbnb/lottie/.+\.class$' '^com/airbnb/lottie/(LottieAnimationView|R)(\$.*)?\.class$'
    IncludeClasses $jar $core '^androidx/core/(os/TraceCompat|util/(Pair|ObjectsCompat)|view/animation/PathInterpolator(Api14|Compat))(\$.*)?\.class$'
    IncludeClasses $jar $okio '^okio/.+\.class$'
    IncludeClasses $jar $collection '^androidx/collection/.+\.class$'
} finally { $jar.Dispose() }

$rules = "$obj/proguard-rules.pro"
$baselineRules = (Get-Content -Raw "$root/config/proguard-rules.pro") -replace '(?m)^-dontshrink\r?\n', ''
[IO.File]::WriteAllText($rules, $baselineRules + "`n" + (Get-Content -Raw "$root/config/dual-mode-rules.pro"))
& $java -cp $r8 com.android.tools.r8.R8 --release --min-api 27 `
    --lib $android --lib $stubs --lib $annotation --lib $jsr305 --lib $animalSniffer `
    --pg-conf $rules --output "$obj/dex" $classes
Check R8
$dexFiles = @(Get-ChildItem -LiteralPath "$obj/dex" -Filter 'classes*.dex')
if ($dexFiles.Count -ne 1 -or $dexFiles[0].Name -ne 'classes.dex') { throw 'Expected exactly classes.dex' }
$dex = [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes($dexFiles[0].FullName))
if ($dex.Contains('Lcom/airbnb/lottie/LottieAnimationView;') -or $dex.Contains('Landroidx/appcompat/')) {
    throw 'Unexpected reference to the unused Lottie view'
}

& "$root/tools/apk-pack.ps1" -SourceApk $resourceApk -DexFile $dexFiles[0].FullName `
    -OutputApk "$obj/unsigned.apk" -StoreDex `
    -DropEntries @('classes.dex','META-INF/MANIFEST.MF','META-INF/ANDROIDD.SF','META-INF/ANDROIDD.RSA')
& "$tools/zipalign.exe" -f 4 "$obj/unsigned.apk" "$obj/aligned.apk"
Check zipalign

$savedPassword = $env:XTC_KEYSTORE_PASSWORD
try {
    if (!$env:XTC_KEYSTORE_PASSWORD) {
        $secret = Read-Host 'XTCSystemUI keystore password' -AsSecureString
        $env:XTC_KEYSTORE_PASSWORD = [Net.NetworkCredential]::new('', $secret).Password
    }
    & $java -jar $signer sign --ks $keystorePath --ks-pass env:XTC_KEYSTORE_PASSWORD `
        --out "$obj/signed.apk" "$obj/aligned.apk"
    Check sign
} finally { $env:XTC_KEYSTORE_PASSWORD = $savedPassword }

$old = Certificate $resourceApk
if (!$old -or $old -ne (Certificate "$obj/signed.apk")) { throw 'Certificate does not match v148' }
& "$tools/zipalign.exe" -c 4 "$obj/signed.apk"
Check 'alignment verification'
& $java -cp $classes "$root/tests/FlowRefractionTest.java"
Check 'flow refraction regression'
$apk = "$output/XTCSystemUI-v$Version.apk"
Copy-Item -LiteralPath "$obj/signed.apk" -Destination $apk -Force
Get-FileHash -LiteralPath $apk -Algorithm SHA256
