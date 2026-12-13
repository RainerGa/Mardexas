# Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later
param([Parameter(Mandatory=$true)][string]$OutputDirectory)
$ErrorActionPreference = 'Stop'
$nativeOutput = [System.IO.Path]::GetFullPath($OutputDirectory)
New-Item -ItemType Directory -Force $nativeOutput | Out-Null
$nativeSource = Join-Path $PSScriptRoot 'src/main/native'
if (-not $env:JAVA_HOME) { throw 'JAVA_HOME with Windows JNI headers is required' }
# Discover an existing Visual Studio installation; never download a compiler during a build.
if (-not (Get-Command cl.exe -ErrorAction SilentlyContinue)) {
    $vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio/Installer/vswhere.exe'
    $visualStudio = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
    if (-not $visualStudio) { throw 'Installed Visual Studio C++ tools are required' }
    Import-Module (Join-Path $visualStudio 'Common7/Tools/Microsoft.VisualStudio.DevShell.dll')
    Enter-VsDevShell -VsInstallPath $visualStudio -SkipAutomaticLocation -DevCmdArguments '-arch=x64 -host_arch=x64'
}
& dumpbin.exe /dependents (Join-Path $env:JAVA_HOME "bin/server/jvm.dll")
& cl.exe /nologo /W4 /WX /O2 /GS /guard:cf /DUNICODE /D_UNICODE /LD "/I$env:JAVA_HOME/include" "/I$env:JAVA_HOME/include/win32" "$nativeSource/windows-guard.c" "/Fo$nativeOutput/guard.obj" /link /DYNAMICBASE /NXCOMPAT /GUARD:CF advapi32.lib "/OUT:$nativeOutput/mardexas-sandbox.dll" "/IMPLIB:$nativeOutput/guard.lib"
if ($LASTEXITCODE -ne 0) { throw 'Windows sandbox guard compilation failed' }
& cl.exe /nologo /W4 /WX /O2 /GS /guard:cf /DUNICODE /D_UNICODE "$nativeSource/windows-supervisor.c" "/Fo$nativeOutput/supervisor.obj" /link /DYNAMICBASE /NXCOMPAT /GUARD:CF advapi32.lib userenv.lib ole32.lib "/OUT:$nativeOutput/mardexas-sandbox.exe"
if ($LASTEXITCODE -ne 0) { throw 'Windows sandbox supervisor compilation failed' }
# Only runtime artifacts belong in the resource directory.
Remove-Item "$nativeOutput/*.obj", "$nativeOutput/*.lib", "$nativeOutput/*.exp" -ErrorAction SilentlyContinue
