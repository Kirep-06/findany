[CmdletBinding()]
param(
    [switch]$Stop,
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$GradleArgs
)

$ErrorActionPreference = 'Stop'

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$imageName = 'findany-android-builder:sdk35-jdk17'
$containerName = 'findany-android-builder-daemon'
$dockerfile = Join-Path $repoRoot 'docker\android-builder.Dockerfile'
$cacheVolume = 'findany-gradle-cache'

if ($Stop) {
    docker rm -f $containerName 2>$null | Out-Null
    Write-Host "Stopped and removed $containerName." -ForegroundColor Yellow
    exit 0
}

if (-not $GradleArgs -or $GradleArgs.Count -eq 0) {
    $GradleArgs = @('testDebugUnitTest', 'assembleDebug')
}

# Build builder image automatically if it does not exist yet
docker image inspect $imageName 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) {
    Write-Host "Building Docker image $imageName (first run only)..." -ForegroundColor Cyan
    docker build -t $imageName -f $dockerfile $repoRoot
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
}

# Ensure persistent builder container is running and mounted to current repoRoot
$needCreate = $false
$state = docker inspect -f "{{.State.Running}}" $containerName 2>$null
if ($LASTEXITCODE -ne 0) {
    $needCreate = $true
} else {
    $mountedSource = docker inspect -f "{{range .Mounts}}{{if eq .Destination `"/workspace`"}}{{.Source}}{{end}}{{end}}" $containerName 2>$null
    if ($mountedSource -and ($mountedSource -ne $repoRoot)) {
        Write-Host "Repo path changed ($mountedSource -> $repoRoot), recreating $containerName..." -ForegroundColor Yellow
        docker rm -f $containerName | Out-Null
        $needCreate = $true
    } elseif ($state -ne 'true') {
        docker start $containerName | Out-Null
    }
}

if ($needCreate) {
    Write-Host "Starting persistent builder container $containerName..." -ForegroundColor Cyan
    docker run -d `
        --name $containerName `
        -v "${repoRoot}:/workspace" `
        -v "${cacheVolume}:/gradle-cache" `
        -w /workspace `
        $imageName `
        sleep infinity | Out-Null
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
    # Clear any stale lock files left by previously removed containers
    docker exec $containerName bash -lc "find /gradle-cache -name '*.lock' -delete" | Out-Null
}

$escapedArgs = ($GradleArgs | ForEach-Object { "'$($_.Replace("'", "'\''"))'" }) -join ' '
$cmd = @"
set -e
sed -i 's/\r$//' gradlew && chmod +x gradlew
./gradlew --project-cache-dir=/gradle-cache/project-cache -Pfindany.buildDir=/gradle-cache/build-out $escapedArgs
if [ -d /gradle-cache/build-out/app/outputs/apk ]; then
  mkdir -p /workspace/app/build/outputs/apk
  cp -r /gradle-cache/build-out/app/outputs/apk/. /workspace/app/build/outputs/apk/
fi
"@

Write-Host "Running in ${containerName}: ./gradlew $($GradleArgs -join ' ')" -ForegroundColor Cyan
$benchmarkEnv = if (Test-Path Env:FINDANY_BENCHMARK) { @('-e', 'FINDANY_BENCHMARK') }
docker exec @benchmarkEnv -w /workspace $containerName bash -lc $cmd
exit $LASTEXITCODE
