param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Platform = 'android-37.0',
    [string]$BuildTools = '36.0.0',
    [Parameter(Mandatory = $true)][string]$Keystore,
    [string]$Alias = 'kvartal-edo',
    [string]$Output = 'release/kvartal-group-edo-v0.01.apk'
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
Invoke-BuildStep "$tools/aapt2.exe" @('compile','--dir',"$source/res",'-o',$resources)
Invoke-BuildStep "$tools/aapt2.exe" @('link','-I',$androidJar,'--manifest',"$source/AndroidManifest.xml",
    '--java',$generated,'-o',$baseApk,$resources)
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
