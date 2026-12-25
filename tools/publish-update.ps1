param(
    [Parameter(Mandatory = $true)][string]$ApkPath,
    [Parameter(Mandatory = $true)][int]$VersionCode,
    [Parameter(Mandatory = $true)][string]$VersionName,
    [ValidateSet("arm64-v8a", "armeabi-v7a", "universal")][string]$Abi = "arm64-v8a",
    [ValidateSet("stable", "beta")][string]$Channel = "stable",
    [string]$Summary = "",
    [string[]]$Highlights = @(),
    [string]$ChangelogPath = "",
    [int]$MinSupportedVersionCode = 0,
    [switch]$Mandatory
)

$ErrorActionPreference = "Stop"

# Read owner endpoint and bearer token strictly from environment variables (never hardcoded).
$ownerUrl = ($env:ORPHEUS_OWNER_URL | ForEach-Object { $_.Trim().TrimEnd('/') })
$ownerToken = ($env:ORPHEUS_OWNER_TOKEN | ForEach-Object { $_.Trim() })
if (-not $ownerUrl -or -not $ownerToken) {
    throw "Set ORPHEUS_OWNER_URL and ORPHEUS_OWNER_TOKEN environment variables before running."
}
if (-not (Test-Path -LiteralPath $ApkPath)) {
    throw "APK not found: $ApkPath"
}

$resolvedApk = (Resolve-Path -LiteralPath $ApkPath).Path
$sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $resolvedApk).Hash.ToLowerInvariant()
$sizeBytes = (Get-Item -LiteralPath $resolvedApk).Length
$changelogMd = if ($ChangelogPath) { Get-Content -Raw -Encoding UTF8 -LiteralPath $ChangelogPath } else { "" }

Write-Host "Uploading $resolvedApk ($sizeBytes bytes, $Abi)..."
$headers = @{
    Authorization      = "Bearer $ownerToken"
    "X-Expected-SHA256" = $sha256
}
$uploadUri = "$ownerUrl/owner/app/releases/$VersionCode/$Abi.apk"
$uploadRes = Invoke-RestMethod -Method Put -Uri $uploadUri -Headers $headers -InFile $resolvedApk -ContentType "application/vnd.android.package-archive"
if (-not $uploadRes.ok) {
    throw "APK upload failed."
}

$payload = @{
    version_code               = $VersionCode
    version_name               = $VersionName
    channel                    = $Channel
    summary                    = $Summary
    highlights                 = @($Highlights | Where-Object { $_ -and $_.Trim().Length -gt 0 })
    changelog_md               = $changelogMd
    min_supported_version_code = $MinSupportedVersionCode
    mandatory                  = [bool]$Mandatory
    apks                       = @{ $Abi = $sha256 }
} | ConvertTo-Json -Depth 5

$pubHeaders = @{ Authorization = "Bearer $ownerToken" }
$pubBytes = [System.Text.Encoding]::UTF8.GetBytes($payload)
$pubRes = Invoke-RestMethod -Method Post -Uri "$ownerUrl/owner/app/release/publish" -Headers $pubHeaders -Body $pubBytes -ContentType "application/json; charset=utf-8"
if (-not $pubRes.ok) {
    throw "Release publish failed."
}

Write-Host "Published Orpheus $VersionName ($VersionCode, $Abi) successfully."
