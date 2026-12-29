# Local test distribution only. Keep the keystore and its Windows user-bound password private.
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$folder = Join-Path $PSScriptRoot '../.waevue-signing'
$store = Join-Path $folder 'local.p12'
$secret = Join-Path $folder 'password.dpapi'
$apk = 'build/outputs/apk/release/Waevue-release-unsigned.apk'
if (!(Test-Path $apk)) { throw 'Run gradlew assembleRelease first' }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
$signer = Join-Path $sdk 'build-tools/35.0.0/lib/apksigner.jar'
if (!(Test-Path $signer)) { throw 'Android SDK build-tools 35.0.0 required' }
New-Item -ItemType Directory -Force $folder | Out-Null
if (!(Test-Path $secret)) {
    if (Test-Path $store) { throw 'Missing local signing password' }
    $random = New-Object byte[] 32
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($random)
    ConvertTo-SecureString ([Convert]::ToBase64String($random)) -AsPlainText -Force |
        ConvertFrom-SecureString | Set-Content -LiteralPath $secret
}
$secure = Get-Content -LiteralPath $secret | ConvertTo-SecureString
try {
    $env:WAEVUE_LOCAL_PASS = [Net.NetworkCredential]::new('', $secure).Password
    if (!(Test-Path $store)) {
        keytool -genkeypair -storetype PKCS12 -keystore $store -storepass:env WAEVUE_LOCAL_PASS -alias local -keyalg RSA -keysize 3072 -dname "CN=Waevue local build" -validity 10000
        if ($LASTEXITCODE) {throw 'Key generation failed'}
    }
    java -jar $signer sign --ks $store --ks-pass env:WAEVUE_LOCAL_PASS --out Waevue-local.apk $apk
    if ($LASTEXITCODE) {throw 'Signing failed'}
    java -jar $signer verify --verbose Waevue-local.apk
    if ($LASTEXITCODE) {throw 'Verification failed'}
} finally {
    Remove-Item Env:WAEVUE_LOCAL_PASS -ErrorAction SilentlyContinue
}
