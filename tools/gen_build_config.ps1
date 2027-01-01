param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[A-Za-z0-9_-]+$')]
    [string]$Variant,

    [Parameter(Mandatory = $true)]
    [ValidateSet('true', 'false')]
    [string]$IsFull,

    [Parameter(Mandatory = $true)]
    [string]$BuildConfigPath,

    [Parameter(Mandatory = $true)]
    [string]$ManifestPath,

    [string]$OAuthClientId = '',

    [string]$OneDriveClientId = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Escape-JavaString([string]$Value) {
    if ($null -eq $Value) {
        return ''
    }
    return $Value.Replace('\', '\\').Replace('"', '\"').Replace("`r", '').Replace("`n", '')
}

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

if ([string]::IsNullOrEmpty($OAuthClientId)) {
    $envId = [Environment]::GetEnvironmentVariable('NARU_OAUTH_CLIENT_ID')
    if ($null -ne $envId) {
        $OAuthClientId = $envId
    }
}
$clientId = $OAuthClientId.Trim()
$escapedId = Escape-JavaString $clientId
$escapedVariant = Escape-JavaString $Variant

if ([string]::IsNullOrEmpty($OneDriveClientId)) {
    $envOdId = [Environment]::GetEnvironmentVariable('NARU_ONEDRIVE_CLIENT_ID')
    if ($null -ne $envOdId) {
        $OneDriveClientId = $envOdId
    }
}
$escapedOdId = Escape-JavaString $OneDriveClientId.Trim()

$bcDir = Split-Path -Parent $BuildConfigPath
if ($bcDir -and -not (Test-Path -LiteralPath $bcDir)) {
    New-Item -ItemType Directory -Path $bcDir -Force | Out-Null
}

$buildConfigLines = @(
    'package io.github.nowwcastle.naru;',
    '',
    'final class BuildConfig {',
    "    static final boolean IS_FULL = $IsFull;",
    "    static final String VARIANT = `"$escapedVariant`";",
    "    static final String DEFAULT_OAUTH_CLIENT_ID = `"$escapedId`";",
    "    static final String DEFAULT_ONEDRIVE_CLIENT_ID = `"$escapedOdId`";",
    '}'
)
[System.IO.File]::WriteAllText($BuildConfigPath, ($buildConfigLines -join "`n") + "`n", $utf8NoBom)

$googleSuffix = '.apps.googleusercontent.com'
$lowerId = $clientId.ToLowerInvariant()
if ($lowerId.EndsWith($googleSuffix) -and $clientId.Length -gt $googleSuffix.Length) {
    $prefix = $clientId.Substring(0, $clientId.Length - $googleSuffix.Length).Trim().ToLowerInvariant()
    if ($prefix -match '^[a-z0-9.+-]+$') {
        $scheme = 'com.googleusercontent.apps.' + $prefix
        $xml = [System.IO.File]::ReadAllText($ManifestPath, $utf8NoBom)
        if ($xml -notmatch [regex]::Escape($scheme)) {
            $nl = if ($xml.Contains("`r`n")) { "`r`n" } else { "`n" }
            $marker = '        </activity>'
            $filter = @(
                '            <intent-filter>',
                '                <action android:name="android.intent.action.VIEW"/>',
                '                <category android:name="android.intent.category.DEFAULT"/>',
                '                <category android:name="android.intent.category.BROWSABLE"/>',
                "                <data android:scheme=`"$scheme`" android:path=`"/oauth2redirect`"/>",
                '            </intent-filter>',
                $marker
            ) -join $nl
            $idx = $xml.IndexOf($marker)
            if ($idx -ge 0) {
                $updated = $xml.Substring(0, $idx) + $filter + $xml.Substring($idx + $marker.Length)
                [System.IO.File]::WriteAllText($ManifestPath, $updated, $utf8NoBom)
            }
        }
    }
}
