<#
.SYNOPSIS
    Build the agent (agent\src) into esys\openlauncher-agent.jar and run its tests. Needs a JDK 17 or newer; no E-Sys.

    The jar is committed, so building OpenLauncher itself needs no Java. It carries the SHA-256 of the sources it was built from
    (cargo test compares it), and the tests run before it is written.

.EXAMPLE
    .\agent\build.ps1
    .\agent\build.ps1 -Jdk "C:\Program Files\Java\jdk-21"
#>
[CmdletBinding()]
param([string]$Jdk = $env:JAVA_HOME)

$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$jar = Join-Path (Split-Path $here) 'esys\openlauncher-agent.jar'
$env:JAVA_TOOL_OPTIONS = $null   # someone's -javaagent must not end up in a build
$env:JDK_JAVA_OPTIONS = $null

# a JDK 17 or newer: the one asked for, JAVA_HOME, or the newest installed one
function Get-JdkVersion([string]$folder) {
    $release = Join-Path $folder 'release'
    if (-not (Test-Path (Join-Path $folder 'bin\javac.exe')) -or -not (Test-Path $release)) { return 0 }
    if ((Get-Content $release -Raw) -match 'JAVA_VERSION="(\d+)') { return [int]$Matches[1] }
    return 0
}

$installed = Get-ChildItem 'C:\Program Files\Java', 'C:\Program Files\Eclipse Adoptium', 'C:\Program Files\Microsoft', 'C:\Program Files\Zulu' -Directory -ErrorAction SilentlyContinue |
    Sort-Object { Get-JdkVersion $_.FullName } -Descending | ForEach-Object { $_.FullName }
$home17 = @($Jdk) + @($installed) | Where-Object { $_ -and (Get-JdkVersion $_) -ge 17 } | Select-Object -First 1
if (-not $home17) { throw 'No JDK 17 or newer found: install one (for example from adoptium.net), or pass -Jdk <folder>' }

function Invoke-Tool([string]$tool, [string[]]$arguments) {
    & $tool @arguments
    if ($LASTEXITCODE -ne 0) { throw "$(Split-Path $tool -Leaf) failed ($LASTEXITCODE)" }
}

function Get-JavaFile([string]$folder) {
    Get-ChildItem (Join-Path $here $folder) -Recurse -Filter *.java | ForEach-Object { $_.FullName }
}

$javac, $java, $jarTool = 'javac', 'java', 'jar' | ForEach-Object { Join-Path $home17 "bin\$_.exe" }
$out = Join-Path ([IO.Path]::GetTempPath()) "openlauncher-agent-$PID"
try {
    $stubs, $classes, $tests = 'stubs', 'classes', 'tests' | ForEach-Object { (New-Item -ItemType Directory -Force (Join-Path $out $_)).FullName }
    $common = '-encoding', 'UTF-8', '-Xlint:-options', '--release', '8'
    Invoke-Tool $javac ($common + '-nowarn', '-d', $stubs + (Get-JavaFile 'stubs'))
    Invoke-Tool $javac ($common + '-Xlint:all,-options,-serial,-try', '-Werror', '-g:source,lines', '-d', $classes, '-cp', $stubs + (Get-JavaFile 'src'))
    Invoke-Tool $javac ('-encoding', 'UTF-8', '-nowarn', '-d', $tests, '-cp', "$stubs;$classes" + (Get-JavaFile 'test'))
    Invoke-Tool $java ('-Djava.awt.headless=true', '-cp', "$classes;$tests;$stubs", 'openlauncher.agent.Tests')

    # the sources' fingerprint: paths and contents in name order, line endings as in the repository (same rule in ocm-core esys.rs)
    $sha = [Security.Cryptography.SHA256]::Create()
    $all = New-Object IO.MemoryStream
    $src = Join-Path $here 'src'
    $names = [string[]](Get-JavaFile 'src' | ForEach-Object { $_.Substring($src.Length + 1).Replace('\', '/') })
    [Array]::Sort($names, [StringComparer]::Ordinal)
    foreach ($n in $names) {
        $text = [IO.File]::ReadAllText((Join-Path $src $n), [Text.Encoding]::UTF8).Replace("`r`n", "`n")
        $b = [Text.Encoding]::UTF8.GetBytes("$n`n$text`n")
        $all.Write($b, 0, $b.Length)
    }
    $hash = -join ($sha.ComputeHash($all.ToArray()) | ForEach-Object { $_.ToString('x2') })

    $manifest = Join-Path $out 'manifest.txt'
    [IO.File]::WriteAllText($manifest, "Main-Class: openlauncher.agent.Main`nSource-SHA256: $hash`n")
    $made = Join-Path $out 'agent.jar'
    # a fixed date: the same sources and JDK give the same jar
    Invoke-Tool $jarTool ('--create', '--file', $made, '--manifest', $manifest, '--date', '2026-01-01T00:00:00Z', '-C', $classes, '.')
    New-Item -ItemType Directory -Force (Split-Path $jar) | Out-Null
    Copy-Item -Force $made $jar
    Write-Host ("Built {0} ({1:N0} KB, sources {2})" -f $jar, ((Get-Item $jar).Length / 1KB), $hash.Substring(0, 12)) -ForegroundColor Green
} finally {
    Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
}
