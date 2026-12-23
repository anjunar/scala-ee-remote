# A load run (docs/ARCHITECTURE.md 8.4): the server on four of the P-cores and with 8 processors, the users on the E-cores.
#   sbt remoteTests/testServerClasspath
#   ./load/run.ps1 work 1000 30             with -Native against what npm/browser-tests/native.mjs has built
# Nobody else may measure or build meanwhile, which LOADRUN.lock in the directory of all projects says to those who look.
[CmdletBinding(PositionalBinding = $false)]
param([string]$Heap = '2g', [int]$Port = 4196, [string]$ClassPath = 'target/test-server.classpath', [switch]$Native, [Parameter(ValueFromRemainingArguments)][string[]]$Run)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$lock = Join-Path $root '../../LOADRUN.lock'
$java = if ($env:JAVA_HOME) { "$env:JAVA_HOME/bin/java" } else { 'java' }
$with = (Get-Content (Join-Path $root $ClassPath) -Raw).Trim()
if (Test-Path $lock) { throw "Somebody measures: $(Get-Content $lock)" }
Set-Content $lock "scala-ee-remote, load run '$Run', since $(Get-Date -Format o)"
try {
  [System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = [IntPtr]0xFF
  $start = [System.Diagnostics.ProcessStartInfo]::new($(if ($Native) { "$root/target/native/test-server.exe" } else { $java }))
  $start.RedirectStandardInput = $true
  $start.RedirectStandardOutput = $true
  $program = if ($Native) { @() } else { '-cp', $with, 'com.anjunar.scalaee.remote.tests.TestServer' }
  @("-Xmx$Heap", '-XX:ActiveProcessorCount=8') + $program + "$Port" | ForEach-Object { $start.ArgumentList.Add($_) }
  $since = [System.Diagnostics.Stopwatch]::StartNew()
  $server = [System.Diagnostics.Process]::Start($start)
  while (($line = $server.StandardOutput.ReadLine()) -notmatch '^listening') { if ($null -eq $line) { throw 'The server did not start.' } }
  Start-Sleep -Milliseconds 300
  $server.Refresh()
  "The server listened after $($since.ElapsedMilliseconds - 300) ms, with $([math]::Round($server.WorkingSet64 / 1MB)) MiB of the machine's memory"
  [System.Diagnostics.Process]::GetCurrentProcess().ProcessorAffinity = [IntPtr]0xFFF0000
  & $java '-Xmx1g' '-cp' $with 'com.anjunar.scalaee.remote.tests.LoadRun' "127.0.0.1:$Port" @Run
  $server.Refresh()
  "The server took $([math]::Round($server.PeakWorkingSet64 / 1MB)) MiB of the machine's memory at most"
} finally {
  if ($server) { $server.StandardInput.Close(); if (-not $server.WaitForExit(20000)) { $server.Kill() } }
  Remove-Item $lock
}
