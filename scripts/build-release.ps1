# Builds the three ShizukuX release APKs into one dist folder.
#
#   .\scripts\build-release.ps1 -VersionCode 2877 -VersionName "ShizukuX 13.6.0.r2877"
#
# Produces:
#   ShizukuX-<version>-dropin.apk        (moe.shizuku.privileged.api, release signing)
#   ShizukuX-<version>-standard.apk      (xyz.shizuku.extra.api, release signing)
#   ShizukuX-<version>-oppo-dropin.apk   (drop-in re-signed with the OPPO testkey)
#
# The OPPO package must be signed with the testkey because OPPO devices reject the debug
# certificate; it cannot be installed over a running drop-in of the other signature.

param(
    [Parameter(Mandatory = $true)][int]$VersionCode,
    [Parameter(Mandatory = $true)][string]$VersionName,
    [string]$DistRoot = 'I:\shizukux\dist',
    [string]$TestKeyStore = 'I:\shizukux\_build\testkey\testkey.jks',
    [string]$TestKeyAlias = 'testkey',
    [string]$TestKeyPass = 'android'
)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { 'C:\Users\32818\AppData\Local\Android\Sdk' }
$buildTools = Join-Path $sdk 'build-tools\37.0.0'
$apksigner = Join-Path $buildTools 'apksigner.bat'
$zipalign = Join-Path $buildTools 'zipalign.exe'

$short = ($VersionName -split '\s+')[-1]          # e.g. 13.6.0.r2877
$dist = Join-Path $DistRoot "ShizukuX-$short-axeron"
New-Item -ItemType Directory -Path $dist -Force | Out-Null

Push-Location $repo
try {
    & .\gradlew.bat :manager:assembleDropinRelease :manager:assembleShizukuxRelease `
        ":manager:lintDropinRelease" `
        "-PshizukuVersionCode=$VersionCode" "-PshizukuVersionName=$VersionName" --console=plain
    if ($LASTEXITCODE -ne 0) { throw "gradle build failed ($LASTEXITCODE)" }
} finally {
    Pop-Location
}

$dropin = Join-Path $repo 'manager\build\outputs\apk\dropin\release\manager-dropin-release.apk'
$standard = Join-Path $repo 'manager\build\outputs\apk\shizukux\release\manager-shizukux-release.apk'

Copy-Item -LiteralPath $dropin -Destination (Join-Path $dist "ShizukuX-$short-dropin.apk") -Force
Copy-Item -LiteralPath $standard -Destination (Join-Path $dist "ShizukuX-$short-standard.apk") -Force
& $apksigner sign --ks $TestKeyStore --ks-pass "pass:$TestKeyPass" --ks-key-alias $TestKeyAlias `
    --out (Join-Path $dist "ShizukuX-$short-oppo-dropin.apk") (Join-Path $dist "ShizukuX-$short-dropin.apk")
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }
$idsig = Join-Path $dist "ShizukuX-$short-oppo-dropin.apk.idsig"
if (Test-Path -LiteralPath $idsig) { Remove-Item -LiteralPath $idsig -Force }

Get-ChildItem -LiteralPath $dist -Filter *.apk | ForEach-Object {
    $sig = & $apksigner verify --min-sdk-version 21 --verbose $_.FullName 2>&1 |
        Select-String 'Verified using v[123] scheme' |
        ForEach-Object { ($_.ToString() -replace '\s+', ' ').Trim() }
    & $zipalign -c -v 4 $_.FullName > $null 2>&1
    $aligned = $LASTEXITCODE -eq 0
    $hash = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash
    [pscustomobject]@{
        File     = $_.Name
        Bytes    = $_.Length
        Aligned  = $aligned
        Sha256   = $hash
        Signing  = ($sig -join '; ')
    }
} | Format-List