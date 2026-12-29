param([string]$Ndk = $env:ANDROID_NDK_HOME)
$ErrorActionPreference = 'Stop'
if (!$Ndk) { throw 'Set ANDROID_NDK_HOME to NDK r28c' }
Set-Location $PSScriptRoot
$env:CGO_ENABLED = '1'
$env:GOOS = 'android'
foreach ($target in @(
    @{Go='amd64'; Abi='x86_64'; Triple='x86_64'},
    @{Go='arm64'; Abi='arm64-v8a'; Triple='aarch64'}
)) {
    $env:GOARCH = $target.Go
    $env:CC = Join-Path $Ndk "toolchains/llvm/prebuilt/windows-x86_64/bin/$($target.Triple)-linux-android26-clang.cmd"
    $out = "../src/main/jniLibs/$($target.Abi)"
    New-Item -ItemType Directory -Force $out | Out-Null
    # Xray's Android dependency anet uses go:linkname to access net.zoneCache.
    go build -mod=readonly -trimpath -buildmode=c-shared -ldflags '-s -w -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384' -o "$out/libwaevue.so" .
    if ($LASTEXITCODE) {throw 'Native build failed'}
    Get-Item "$out/libwaevue.so" | Select-Object Name,Length
}
