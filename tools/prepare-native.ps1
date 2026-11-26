param(
    [string]$NdkPath = "$env:LOCALAPPDATA/Android/Sdk/ndk/28.2.13676358",
    [string[]]$Abis = @("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
)
$ErrorActionPreference = "Stop"
$projectRoot = Split-Path $PSScriptRoot -Parent
$dependencies = Join-Path $projectRoot ".native-deps"
New-Item -ItemType Directory -Force -Path $dependencies | Out-Null
$archive = Join-Path $dependencies "ffmpeg-8.0.3.tar.xz"
if (!(Test-Path $archive)) {
    Invoke-WebRequest "https://ffmpeg.org/releases/ffmpeg-8.0.3.tar.xz" -OutFile $archive
}
if (!(Test-Path (Join-Path $dependencies "ffmpeg-8.0.3/configure"))) {
    & tar.exe -xf $archive -C $dependencies
    if ($LASTEXITCODE -ne 0) { throw "Cannot extract FFmpeg source" }
}
if (!(Test-Path (Join-Path $dependencies "w64devkit/bin/gcc.exe"))) {
    $release = Invoke-RestMethod "https://api.github.com/repos/skeeto/w64devkit/releases/tags/v2.11.0"
    $asset = $release.assets | Where-Object name -eq "w64devkit-x64-2.11.0.7z.exe"
    $installer = Join-Path $dependencies "w64devkit.exe"
    Invoke-WebRequest $asset.browser_download_url -OutFile $installer
    $digest = "sha256:" + (Get-FileHash $installer -Algorithm SHA256).Hash.ToLower()
    if ($digest -ne $asset.digest) { throw "Host toolchain checksum mismatch" }
    & $installer -y "-o$dependencies"
    if ($LASTEXITCODE -ne 0) { throw "Cannot extract host compiler" }
}
$makeRoot = Join-Path $dependencies "msys-make"
if (!(Test-Path (Join-Path $makeRoot "usr/bin/make.exe"))) {
    New-Item -ItemType Directory -Force -Path $makeRoot | Out-Null
    $makeArchive = Join-Path $dependencies "make.pkg.tar.zst"
    Invoke-WebRequest "https://repo.msys2.org/msys/x86_64/make-4.4.1-2-x86_64.pkg.tar.zst" -OutFile $makeArchive
    & tar.exe -xf $makeArchive -C $makeRoot
    if ($LASTEXITCODE -ne 0) { throw "Cannot extract MSYS make" }
}
$env:ANDROID_NDK_HOME = $NdkPath
$gitBash = Join-Path $env:ProgramFiles "Git/bin/bash.exe"
& $gitBash (Join-Path $PSScriptRoot "build-ffmpeg-android.sh") @Abis
if ($LASTEXITCODE -ne 0) { throw "FFmpeg build failed" }
