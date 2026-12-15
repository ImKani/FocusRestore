# SPDX-License-Identifier: GPL-3.0-only
# ImKani / FocusRestore / https://github.com/ImKani/FocusRestore
param(
    [ValidateSet('Verify', 'Developer', 'Author')]
    [string]$Mode = 'Verify',
    [switch]$FullLint
)

$ErrorActionPreference = 'Stop'
chcp 65001 > $null
[Console]::InputEncoding = [Console]::OutputEncoding = $OutputEncoding = [System.Text.UTF8Encoding]::new($false)

$repo = Split-Path -Parent $PSScriptRoot
$workspace = Split-Path -Parent $repo
$tools = Join-Path $workspace 'EnvTools'
$env:JAVA_HOME = Join-Path $tools 'jdk-21.0.13+9'
$env:ANDROID_HOME = Join-Path $tools 'Android/Sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = Join-Path $workspace '.gradle-local'
$env:ANDROID_USER_HOME = Join-Path $env:GRADLE_USER_HOME 'android-user'
$env:TEMP = Join-Path $env:GRADLE_USER_HOME 'tmp'
$env:TMP = $env:TEMP
New-Item -ItemType Directory -Force -Path $env:TEMP, $env:ANDROID_USER_HOME | Out-Null

$gradle = Join-Path $tools 'gradle-9.7.1/bin/gradle.bat'
$buildTools = Join-Path $env:ANDROID_HOME 'build-tools/36.0.0'
$signing = if ($Mode -eq 'Author') { 'author' } else { 'developer' }
$gradleArgs = @('-p', $repo, '--offline', '--no-daemon', '--max-workers=1',
    "-Pfocusrestore.signing=$signing", '-Pfocusrestore.workspaceOutput=true')

if ($Mode -eq 'Verify') {
    $gradleArgs += @(':app:testDebugUnitTest', ':testnotifier:testDebugUnitTest',
        ':app:lintVitalRelease', ':testnotifier:lintDebug', '--continue')
    if ($FullLint) { $gradleArgs += @(':app:lintDebug', ':app:lintRelease', ':testnotifier:lintRelease') }
    & $gradle @gradleArgs
    exit $LASTEXITCODE
}

& $gradle @gradleArgs :app:clean :testnotifier:clean :app:assembleDebug :app:assembleRelease :testnotifier:assembleDebug :testnotifier:assembleRelease
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$output = Join-Path $env:GRADLE_USER_HOME "focusrestore-build/$signing"
$authorFingerprint = 'ab5d2f5fc4ccca5360966a99a61c356e6446cab8562f69a466c58a1da95c5afd'
foreach ($module in 'app', 'testnotifier') {
    foreach ($variant in 'debug', 'release') {
        $apkDirectory = Join-Path $output "$module/outputs/apk/$variant"
        $apks = @(Get-ChildItem -LiteralPath $apkDirectory -Filter '*.apk' -File)
        if ($apks.Count -ne 1) { throw "预期每个变体只有一个 APK，路径 $apkDirectory" }
        $apk = $apks[0]
        & (Join-Path $buildTools 'aapt2.exe') dump badging $apk.FullName |
            Select-String '^(package:|sdkVersion:|minSdkVersion:|targetSdkVersion:|application-debuggable)'
        if ($LASTEXITCODE -ne 0) { throw "无法读取 APK 清单 $($apk.Name)" }

        if ($Mode -eq 'Author') {
            $signatures = & (Join-Path $buildTools 'apksigner.bat') verify --verbose --print-certs $apk.FullName
            if ($LASTEXITCODE -ne 0 -or $signatures -notcontains "Signer #1 certificate SHA-256 digest: $authorFingerprint") {
                throw "作者签名核验失败 $($apk.Name)"
            }
            $signatures | Select-String '^(Verified using v2|Signer #1 certificate SHA-256 digest:)'
        } elseif (!$apk.Name.EndsWith('-developer-unsigned.apk')) {
            throw "开发 APK 缺少未签名标记 $($apk.Name)"
        }
        Get-FileHash -Algorithm SHA256 -LiteralPath $apk.FullName
    }
}
