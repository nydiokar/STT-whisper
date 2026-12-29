# Builds libtinyasr_jni.so for the app's ABIs from the pinned tinyasr revision and installs the model packs.
#
#   powershell -ExecutionPolicy Bypass -File android\tinyasr\build.ps1              # library and models
#   powershell -ExecutionPolicy Bypass -File android\tinyasr\build.ps1 -ModelsOnly  # models only (the .so files are committed)
#
# Needs git, rustup and NDK 27.0.12077973. Nothing is installed system-wide except the three Rust targets.
param([switch]$ModelsOnly, [string]$Work = "$env:LOCALAPPDATA\tinyasr-build")
$ErrorActionPreference = 'Stop'

$Revision = 'c2e03f26442ab2e4b9e14c3919a85eede2f86d84'       # github.com/dkaraush/tinyasr, API version 10, Apache-2.0
$ModelRevision = '0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239'  # huggingface.co/TelegramMessenger/TinyASR, Apache-2.0
$Models = [ordered]@{                                        # SHA-256 of the .gz as published
    'en-ru-uk.tzf'          = '5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53'
    'bg-sr-hr-bs-sl-mk.tzf' = '5a0818f88129b4ca15a6e5684901329a056661d9b8b8025d69ac8bb242d9d189'
    'silero_vad.onnx'       = '4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13'
}
$App = Join-Path $PSScriptRoot '..\app\src\main' | Resolve-Path
New-Item -ItemType Directory -Force $Work | Out-Null

function Invoke-Checked([string]$Exe, [string[]]$Arguments) {
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed with exit code $LASTEXITCODE" }
}

$assets = Join-Path $App 'assets\tinyasr'
New-Item -ItemType Directory -Force $assets | Out-Null
foreach ($name in $Models.Keys) {
    $gz = Join-Path $Work "$name.gz"
    if (-not (Test-Path $gz) -or (Get-FileHash $gz -Algorithm SHA256).Hash -ne $Models[$name]) {
        Invoke-Checked 'curl.exe' @('-fsSL', '--retry', '3', '-o', $gz, "https://huggingface.co/TelegramMessenger/TinyASR/resolve/$ModelRevision/models/$name.gz")
    }
    if ((Get-FileHash $gz -Algorithm SHA256).Hash -ne $Models[$name]) { throw "$name.gz: checksum mismatch" }
    $in = [IO.File]::OpenRead($gz); $out = [IO.File]::Create((Join-Path $assets $name))
    try {
        $unzip = New-Object IO.Compression.GZipStream($in, [IO.Compression.CompressionMode]::Decompress)
        $unzip.CopyTo($out)
    } finally { $out.Dispose(); $in.Dispose() }
    Write-Host "model   $name"
}
if ($ModelsOnly) { return }

$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$bin = Join-Path $sdk 'ndk\27.0.12077973\toolchains\llvm\prebuilt\windows-x86_64\bin'
$src = Join-Path $Work 'src'
if (-not (Test-Path "$src\.git")) {
    Invoke-Checked 'git' @('init', '-q', $src)
    Invoke-Checked 'git' @('-C', $src, 'remote', 'add', 'origin', 'https://github.com/dkaraush/tinyasr.git')
    Invoke-Checked 'git' @('-C', $src, 'sparse-checkout', 'set', 'include', 'src')
}
Invoke-Checked 'git' @('-C', $src, 'config', 'core.autocrlf', 'false') # the patches below are LF
Invoke-Checked 'git' @('-C', $src, 'fetch', '-q', '--depth', '1', '--filter=blob:none', 'origin', $Revision)
Invoke-Checked 'git' @('-C', $src, 'checkout', '-q', '--detach', $Revision)
Invoke-Checked 'git' @('-C', $src, 'rm', '-q', '-r', '--cached', 'src')           # write the sources afresh, unpatched
Invoke-Checked 'git' @('-C', $src, 'reset', '-q', $Revision, '--', 'src')
Invoke-Checked 'git' @('-C', $src, 'checkout', '-q', $Revision, '--', 'src')
foreach ($patch in Get-ChildItem $PSScriptRoot -Filter *.patch) {
    Invoke-Checked 'git' @('-C', $src, 'apply', $patch.FullName)
    Write-Host "patch   $($patch.Name)"
}

$env:CARGO_TARGET_DIR = Join-Path $Work 'target'
# The 32-bit ARM kernels are NEON assembly; the Rust target leaves NEON off, every Android 15 device has it.
$env:CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_RUSTFLAGS = '-C target-feature=+neon'
$abis = @(
    @{ Abi = 'arm64-v8a';   Rust = 'aarch64-linux-android';   Clang = 'aarch64-linux-android' },
    @{ Abi = 'armeabi-v7a'; Rust = 'armv7-linux-androideabi'; Clang = 'armv7a-linux-androideabi' },
    @{ Abi = 'x86_64';      Rust = 'x86_64-linux-android';    Clang = 'x86_64-linux-android' }
)
foreach ($t in $abis) {
    Invoke-Checked 'rustup' @('target', 'add', $t.Rust)
    Invoke-Checked 'cargo' @('build', '--release', '--features', 'c-api', '--target', $t.Rust, '--manifest-path', "$src\Cargo.toml")
    $dir = Join-Path $App "jniLibs\$($t.Abi)"
    New-Item -ItemType Directory -Force $dir | Out-Null
    # 16 KB pages for Android 15+; only the JNI functions are exported.
    Invoke-Checked "$bin\clang.exe" @("--target=$($t.Clang)28", '-O2', '-Wall', '-Wextra', '-Werror', '-shared', '-fPIC', '-fvisibility=hidden',
        "-I$src\include", (Join-Path $App 'cpp\tinyasr_jni.c'), "$env:CARGO_TARGET_DIR\$($t.Rust)\release\libtinyasr.a",
        '-ldl', '-lm', '-Wl,-z,max-page-size=16384', '-Wl,--gc-sections', '-Wl,--exclude-libs,ALL', '-Wl,--no-undefined', '-s', '-o', "$dir\libtinyasr_jni.so")
    Write-Host ("library {0,-12} {1:N0} bytes" -f $t.Abi, (Get-Item "$dir\libtinyasr_jni.so").Length)
}
