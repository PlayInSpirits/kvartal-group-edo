param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Platform = 'android-37.0',
    [string]$BuildTools = '36.0.0',
    [Parameter(Mandatory = $true)][string]$Keystore,
    [Parameter(Mandatory = $true)][string]$ServerUrl,
    [string]$LanCertificate,
    [string]$Version = 'v0.05-1',
    [string]$Alias = 'kvartal-edo',
    [string]$Output
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$work = Join-Path $root 'build'
$tools = Join-Path $Sdk "build-tools/$BuildTools"
$androidJar = Join-Path $Sdk "platforms/$Platform/android.jar"
$source = Join-Path $root 'android'
$keystorePath = (Resolve-Path -LiteralPath $Keystore).Path
if (!$env:EDO_APK_STORE_PASSWORD) { throw 'Set EDO_APK_STORE_PASSWORD for the signing keystore.' }
if (!(Test-Path -LiteralPath $androidJar)) { throw "Android platform not found at $androidJar" }
$server = [uri]$ServerUrl
if (!$server.IsAbsoluteUri -or $server.Scheme -ne 'https' -or $server.AbsolutePath -ne '/' -or
    $server.Query -or $server.Fragment -or $server.UserInfo -or $server.Host -notmatch '^[a-zA-Z0-9.-]+$') {
    throw 'Use an HTTPS origin without an API path.'
}
$origin = $server.GetLeftPart([UriPartial]::Authority)
if ($Version -cnotmatch '^v([0-9]{1,4})\.([0-9]{2})(?:-([1-9][0-9]?))?$') {
    throw 'Version must use v0.01 or v0.01-1 format.'
}
$versionCode = 10000 * [int]$Matches[1] + 100 * [int]$Matches[2] + [int]$Matches[3]
if ($versionCode -le 0) { throw 'Version code must be positive.' }
if (!$Output) { $Output = "release/kvartal-group-edo-$Version.apk" }
$outputPath = if ([IO.Path]::IsPathRooted($Output)) { $Output } else { Join-Path $root $Output }

function Invoke-BuildStep([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed with exit code $LASTEXITCODE" }
}

New-Item -ItemType Directory -Force -Path $work,(Split-Path $outputPath -Parent) | Out-Null
$stage = Join-Path $work ([Guid]::NewGuid().ToString('N'))
$classes = Join-Path $stage 'classes'
$generated = Join-Path $stage 'generated'
$dex = Join-Path $stage 'dex'
$resources = Join-Path $stage 'resources.zip'
$baseApk = Join-Path $stage 'base.apk'
$aligned = Join-Path $stage 'aligned.apk'
New-Item -ItemType Directory -Path $stage,$classes,$generated,$dex | Out-Null
$res = Join-Path $stage 'res'
Copy-Item -LiteralPath "$source/res" -Destination $res -Recurse
$manifest = Join-Path $stage 'AndroidManifest.xml'
[xml]$androidManifest = Get-Content -Raw -LiteralPath "$source/AndroidManifest.xml"
$namespace = 'http://schemas.android.com/apk/res/android'
$androidManifest.DocumentElement.SetAttribute('versionCode', $namespace, "$versionCode")
$androidManifest.DocumentElement.SetAttribute('versionName', $namespace, $Version.Substring(1))
$androidManifest.Save($manifest)
if ($LanCertificate) {
    $raw = Join-Path $res 'raw'
    New-Item -ItemType Directory -Force $raw | Out-Null
    Copy-Item -LiteralPath $LanCertificate -Destination (Join-Path $raw 'lan_ca.crt')
    @"
<network-security-config>
    <base-config cleartextTrafficPermitted="false"/>
    <domain-config cleartextTrafficPermitted="false">
        <domain>$($server.Host)</domain>
        <trust-anchors><certificates src="@raw/lan_ca"/></trust-anchors>
    </domain-config>
</network-security-config>
"@ | Set-Content -LiteralPath (Join-Path $res 'xml/network_security.xml') -Encoding ASCII
}
Invoke-BuildStep "$tools/aapt2.exe" @('compile','--dir',$res,'-o',$resources)
Invoke-BuildStep "$tools/aapt2.exe" @('link','-I',$androidJar,'--manifest',$manifest,
    '--java',$generated,'-o',$baseApk,$resources)
$configuration = Join-Path $generated 'BuildConfig.java'
('package ru.kvartalgroup.edo; final class BuildConfig { static final String SERVER = "' + $origin + '"; }') |
    Set-Content -LiteralPath $configuration -Encoding ASCII
$java = @(Get-ChildItem -Recurse -File $source,$generated -Filter '*.java' | ForEach-Object FullName)
Invoke-BuildStep 'javac.exe' (@('-encoding','UTF-8','--release','8','-classpath',$androidJar,'-d',$classes) + $java)
$classJar = Join-Path $stage 'classes.jar'
Invoke-BuildStep 'jar.exe' @('cf',$classJar,'-C',$classes,'.')
Invoke-BuildStep "$tools/d8.bat" @('--min-api','26','--lib',$androidJar,'--output',$dex,$classJar)
Push-Location $dex
try {
    Invoke-BuildStep "$tools/aapt.exe" @('add',$baseApk,'classes.dex')
} finally {
    Pop-Location
}
Invoke-BuildStep "$tools/zipalign.exe" @('-f','4',$baseApk,$aligned)
Invoke-BuildStep "$tools/apksigner.bat" @('sign','--ks',$keystorePath,'--ks-key-alias',$Alias,
    '--ks-pass','env:EDO_APK_STORE_PASSWORD','--out',$outputPath,$aligned)
Invoke-BuildStep "$tools/apksigner.bat" @('verify','--verbose',$outputPath)
Get-FileHash -Algorithm SHA256 -LiteralPath $outputPath
