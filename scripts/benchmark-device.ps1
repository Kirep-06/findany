<#
.SYNOPSIS
Measures FindAny startup and memory on an authorized Android device and checks the release APK.
.EXAMPLE
.\scripts\benchmark-device.ps1 -Serial DEVICE_SERIAL
.EXAMPLE
.\scripts\benchmark-device.ps1 -DockerContainer findany-android-builder-daemon -ApkOnly
.EXAMPLE
.\scripts\benchmark-device.ps1 -DockerContainer findany-android-builder-daemon -ScrollSeconds 30
#>
[CmdletBinding()]
param(
    [string]$Serial,
    [string]$DockerContainer,
    [string]$ApkPath = (Join-Path $PSScriptRoot '..\app\build\outputs\apk\release\app-release.apk'),
    [switch]$ApkOnly,
    [ValidateRange(0, 300)]
    [int]$IdleSeconds = 3,
    [ValidateRange(0, 300)]
    [int]$ScrollSeconds = 0
)

$ErrorActionPreference = 'Stop'
$Package = 'com.findany.app'
$BuildTools = '35.0.0'
$MaxApkBytes = 3500000

function Invoke-Checked {
    param([string]$Program, [string[]]$Arguments)

    $output = & $Program @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Program $($Arguments -join ' ') failed (exit $LASTEXITCODE). $($output -join ' ')"
    }
    return $output
}

function Find-AndroidTool {
    param([string]$Name, [string]$SdkLocation)

    $command = Get-Command "$Name.exe" -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($command) { return $command.Source }

    $sdkRoots = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)
    if ($env:LOCALAPPDATA) { $sdkRoots += (Join-Path $env:LOCALAPPDATA 'Android\Sdk') }
    foreach ($root in $sdkRoots) {
        if ($root) {
            $tool = Join-Path $root $SdkLocation
            if (Test-Path -LiteralPath $tool -PathType Leaf) { return $tool }
        }
    }
    throw "Cannot find $Name. Add it to PATH, set ANDROID_HOME, or pass -DockerContainer."
}

function Invoke-Adb {
    param([string[]]$Arguments)

    if ($Serial) { $Arguments = @('-s', $Serial) + $Arguments }
    if ($DockerContainer) {
        return Invoke-Checked -Program 'docker' -Arguments (@('exec', $DockerContainer, 'adb') + $Arguments)
    }
    return Invoke-Checked -Program $LocalAdb -Arguments $Arguments
}

function Get-TotalPss {
    $meminfo = (Invoke-Adb -Arguments @('shell', 'dumpsys', 'meminfo', $Package)) -join "`n"
    $pss = [regex]::Match($meminfo, 'TOTAL PSS:\s*(\d+)')
    if (-not $pss.Success) {
        $pss = [regex]::Match($meminfo, '(?m)^\s*TOTAL\s+(\d+)\s+')
    }
    if (-not $pss.Success) { throw "Total PSS missing for $Package. Check that the app is running." }
    return [long]$pss.Groups[1].Value
}

$apk = Get-Item -LiteralPath $ApkPath
if ($apk.PSIsContainer) { throw "Expected an APK file at $ApkPath." }
if ($apk.Length -gt $MaxApkBytes) { throw "APK is $($apk.Length) bytes. The limit is $MaxApkBytes bytes." }

if ($DockerContainer) {
    $repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
    $repoPrefix = $repoRoot + [IO.Path]::DirectorySeparatorChar
    if (-not $apk.FullName.StartsWith($repoPrefix, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'With -DockerContainer, the APK must be inside the repository mounted at /workspace.'
    }
    $containerApk = '/workspace/' + $apk.FullName.Substring($repoPrefix.Length).Replace('\', '/')
    $containerHash = Invoke-Checked -Program 'docker' -Arguments @('exec', $DockerContainer, 'sha256sum', $containerApk)
    if (($containerHash -split '\s+')[0] -ne (Get-FileHash -LiteralPath $apk.FullName).Hash) {
        throw 'The APK in the container differs from the host APK.'
    }
    $aaptProgram = 'docker'
    $aaptPrefix = @('exec', $DockerContainer, "/opt/android-sdk/build-tools/$BuildTools/aapt2")
    $aaptApk = $containerApk
} else {
    $aaptProgram = Find-AndroidTool -Name 'aapt2' -SdkLocation "build-tools\$BuildTools\aapt2.exe"
    $aaptPrefix = @()
    $aaptApk = $apk.FullName
}

$permissions = Invoke-Checked -Program $aaptProgram -Arguments ($aaptPrefix + @('dump', 'permissions', $aaptApk))
if ($permissions -match '\bandroid\.permission\.(INTERNET|ACCESS_NETWORK_STATE)\b') {
    throw 'APK requests a network permission.'
}
$manifest = Invoke-Checked -Program $aaptProgram -Arguments ($aaptPrefix + @('dump', 'xmltree', $aaptApk, '--file', 'AndroidManifest.xml'))
if (-not ($manifest -match 'android:allowBackup\([^)]*\)\s*=\s*(false|\(type 0x12\)0x0)\s*$')) {
    throw 'APK manifest must explicitly set android:allowBackup to false.'
}
Write-Host ('APK {0:F3} MB ({1} bytes), zero network permissions, allowBackup=false' -f ($apk.Length / 1000000), $apk.Length)
if ($ApkOnly) { return }

if (-not $DockerContainer) { $LocalAdb = Find-AndroidTool -Name 'adb' -SdkLocation 'platform-tools\adb.exe' }
$deviceState = Invoke-Adb -Arguments @('get-state')
if ($deviceState -ne 'device') { throw "ADB device is not ready ($deviceState)." }
$model = Invoke-Adb -Arguments @('shell', 'getprop', 'ro.product.model')
$api = Invoke-Adb -Arguments @('shell', 'getprop', 'ro.build.version.sdk')
Write-Host "Device $model (API $api)"

$times = @(1..5 | ForEach-Object {
    $launch = (Invoke-Adb -Arguments @('shell', 'am', 'start', '-S', '-W', '-n', "$Package/.ui.MainActivity")) -join "`n"
    $time = [regex]::Match($launch, '(?m)^TotalTime:\s*(\d+)\s*$')
    if ($launch -notmatch '(?m)^Status:\s+ok\s*$' -or -not $time.Success -or
        ($launch -match '(?m)^LaunchState:\s*(\w+)' -and $Matches[1] -ne 'COLD')) {
        throw "Cold start $_ did not report a valid launch time. $launch"
    }
    [int]$time.Groups[1].Value
})
$median = ($times | Sort-Object)[2]
Write-Host "Cold start TotalTime (ms) $($times -join ', '), median $median ms"
Start-Sleep -Seconds $IdleSeconds
$idlePss = Get-TotalPss
Write-Host ('Idle Total PSS {0:F2} MiB ({1} KiB)' -f ($idlePss / 1024), $idlePss)

if ($ScrollSeconds -gt 0) {
    Write-Host "Search for images and scroll through 100+ thumbnails now. Sampling PSS for $ScrollSeconds seconds."
    $peak = $idlePss
    $timer = [Diagnostics.Stopwatch]::StartNew()
    do {
        $peak = [Math]::Max($peak, (Get-TotalPss))
        Start-Sleep -Milliseconds 500
    } while ($timer.Elapsed.TotalSeconds -lt $ScrollSeconds)
    Write-Host ('Peak sampled Total PSS {0:F2} MiB ({1} KiB)' -f ($peak / 1024), $peak)
}
