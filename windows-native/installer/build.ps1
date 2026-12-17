param(
    [Parameter(Mandatory = $true)][string]$ToolchainRoot,
    [string]$InnoCompiler = "",
    [switch]$CompareRuntime
)

$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$env:CARGO_HOME = Join-Path $ToolchainRoot ".cargo"
$env:CARGO_TARGET_DIR = Join-Path $ToolchainRoot "rust-target"
$env:NUGET_PACKAGES = Join-Path $ToolchainRoot ".nuget\packages"
$env:DOTNET_CLI_HOME = Join-Path $ToolchainRoot ".dotnet"
$env:DOTNET_CLI_TELEMETRY_OPTOUT = "1"

if (-not $InnoCompiler) {
    $candidate = Get-Command ISCC.exe -ErrorAction SilentlyContinue
    if ($candidate) { $InnoCompiler = $candidate.Source }
    else {
        $portable = Join-Path $ToolchainRoot "tools\inno6\ISCC.exe"
        $standard = Join-Path ${env:ProgramFiles(x86)} "Inno Setup 6\ISCC.exe"
        if (Test-Path -LiteralPath $portable) { $InnoCompiler = $portable } else { $InnoCompiler = $standard }
    }
}
if (-not (Test-Path -LiteralPath $InnoCompiler -PathType Leaf)) { throw "ISCC.exe was not found" }

$version = (Get-Content -Raw (Join-Path $root "VERSION")).Trim()
if ($version -notmatch '^\d+\.\d+\.\d+$') { throw "Invalid VERSION" }

Push-Location (Join-Path $root "native-core")
try {
    cargo build --release --locked --offline -p tf-audio-desktop -p tf-core
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
} finally {
    Pop-Location
}

$project = Join-Path $root "windows-native\src\TrackFerry.Desktop\TrackFerry.Desktop.csproj"
$iss = Join-Path $PSScriptRoot "TrackFerry.build.iss"
[IO.File]::WriteAllText($iss, [IO.File]::ReadAllText((Join-Path $PSScriptRoot "TrackFerry.iss")), [Text.UTF8Encoding]::new($true))
function Build-Package([string]$Runtime, [string]$Publish, [string]$Name) {
    dotnet publish $project -c Release -r win-x64 --self-contained $Runtime --nologo `
        -p:NuGetAudit=false -p:RestoreIgnoreFailedSources=true -p:DebugType=None -p:DebugSymbols=false `
        "-p:Version=$version" "-p:AssemblyVersion=$version.0" "-p:FileVersion=$version.0" -o $Publish
    if ($LASTEXITCODE -ne 0) { throw "Windows build failed" }
    foreach ($library in @("tf_audio_desktop.dll", "tf_core.dll")) {
        Copy-Item -LiteralPath (Join-Path $env:CARGO_TARGET_DIR "release\$library") -Destination $Publish
    }
    & (Join-Path $PSScriptRoot "test-policy.ps1") -Library (Join-Path $Publish "tf_core.dll") `
        -Fixtures (Join-Path $root "native-core\testdata\policy_cases.json")
    dotnet run --project (Join-Path $root "windows-native\contract") -c Release -p:NuGetAudit=false `
        -- (Join-Path $Publish "tf_core.dll") (Join-Path $root "native-core\testdata")
    if ($LASTEXITCODE -ne 0) { throw "Windows native contracts failed" }
    & $InnoCompiler "/DAppVersion=$version" "/DPublishDir=$Publish" "/O$root" "/F$Name" $iss
    if ($LASTEXITCODE -ne 0) { throw "Inno Setup compilation failed" }
    $asset = Get-Item -LiteralPath (Join-Path $root "$Name.exe")
    "ARTIFACT $($asset.Name) $($asset.Length) $((Get-FileHash -LiteralPath $asset.FullName -Algorithm SHA256).Hash)"
}

Build-Package "true" (Join-Path $root "publish") "trackferry-windows-$version-x64-setup"
if ($CompareRuntime) {
    Build-Package "false" (Join-Path $root "publish-framework") "trackferry-windows-$version-x64-framework-size-check"
}
