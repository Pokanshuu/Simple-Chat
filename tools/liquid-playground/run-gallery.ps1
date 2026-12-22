# Simple UI is the source of truth. Keep the existing chat preview path.
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$ui=(Resolve-Path (Join-Path $root '../Simple_UI')).Path
& (Join-Path $ui 'scripts/run-liquid.ps1') -BuildOnly
$built=Join-Path $ui 'artifacts/liquid-target/debug/liquid-gallery.exe'
$exe=Join-Path $root 'artifacts/liquid-gallery.exe'
if(!(Test-Path -LiteralPath (Join-Path $root 'artifacts'))){New-Item -ItemType Directory -Path (Join-Path $root 'artifacts') | Out-Null}
if((Test-Path -LiteralPath $exe) -and (Get-Process -Name 'liquid-gallery' -ErrorAction Ignore | Where-Object {$_.Path -eq $exe})) {
    Rename-Item -LiteralPath $exe -NewName ('liquid-gallery-previous-'+(Get-Date -Format yyyyMMddHHmmssfff)+'.exe')
}
Copy-Item -LiteralPath $built -Destination $exe -Force
if ((Get-FileHash -LiteralPath $built).Hash -ne (Get-FileHash -LiteralPath $exe).Hash) { throw 'Gallery copy does not match build.' }
Start-Process -FilePath $exe -PassThru
