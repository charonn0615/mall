# Confirmed-order Agent phase 2: offline unit test runner
#
# Usage (in PowerShell):
#   powershell -ExecutionPolicy Bypass -File docs\agent\run-offline-tests.ps1
# or directly:
#   .\docs\agent\run-offline-tests.ps1
#
# What it does:
#   1. Locate the hmall project root (this script lives in hmall/docs/agent/)
#   2. Run offline unit tests for hm-api / order-service / agent-service
#      (no Nacos/Redis/MySQL/RabbitMQ/Seata required; all downstream deps
#      are mocked with Mockito)
#   3. Verify hm-service has NO uncommitted changes
#   4. Parse surefire XML reports and print a Tests run summary
#
# NOTE: this file is intentionally pure ASCII so it parses correctly under
# Windows PowerShell 5.1 regardless of file encoding / BOM.

$ErrorActionPreference = "Stop"

# 1. Locate project root (two parents up from docs/agent)
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root
Write-Host "==> project root: $root" -ForegroundColor Cyan
if (-not (Test-Path "pom.xml")) {
    Write-Host "[ERROR] pom.xml not found. Make sure this script is under hmall/docs/agent/." -ForegroundColor Red
    exit 1
}

# 2. Run offline unit tests (-am also builds upstream modules hm-common / hm-api
#    in the reactor, so a stale hm-api jar in the local repository cannot break
#    compilation of order-service / agent-service test code)
if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) {
    Write-Host "[ERROR] mvn not found on PATH. Run this script from the IDEA Terminal, or add Maven to PATH." -ForegroundColor Red
    exit 1
}
# -DfailIfNoTests=false: hm-common has no test classes and is pulled into the
# reactor by -am; without this flag surefire fails it with "No tests were executed!".
#
# The workspace path contains Chinese directory names. On this Windows setup,
# Maven/Javac can lose the workspace classpath during a full rebuild when run
# from that path, even though the class files are present. A temporary SUBST
# drive keeps the Maven project path ASCII without changing the repository.
$buildExitCode = 1
$buildDrive = "X:"
$mapped = $false
try {
    if ((subst) -match "^$([regex]::Escape($buildDrive))") {
        Write-Host "[ERROR] $buildDrive is already mapped. Close that mapping and retry." -ForegroundColor Red
        exit 1
    }
    subst $buildDrive $root
    if ($LASTEXITCODE -ne 0) {
        Write-Host "[ERROR] Failed to map temporary build drive $buildDrive." -ForegroundColor Red
        exit 1
    }
    $mapped = $true
    Set-Location "$buildDrive\"
    & mvn -pl hm-api,agent-service,order-service -am test -DfailIfNoTests=false
    $buildExitCode = $LASTEXITCODE
} finally {
    if ($mapped) {
        Set-Location $root
        subst $buildDrive /d | Out-Null
    }
}
if ($buildExitCode -ne 0) {
    Write-Host "[FAILED] Test failures detected. Paste the failure section back to the session." -ForegroundColor Red
    exit $buildExitCode
}

# 3. Verify hm-service is untouched
Write-Host "==> verify hm-service cleanliness" -ForegroundColor Cyan
if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
    Write-Host "[WARN] git not found on PATH; skipping hm-service check" -ForegroundColor Yellow
} else {
    $hmServiceChanges = git status --porcelain -- hm-service
    if ($LASTEXITCODE -ne 0) {
        Write-Host "[WARN] git failed or not a repository; skipping hm-service check" -ForegroundColor Yellow
    } elseif ($hmServiceChanges) {
        Write-Host "[FAILED] hm-service has uncommitted changes:" -ForegroundColor Red
        $hmServiceChanges
        exit 1
    } else {
        Write-Host "[OK] hm-service has no changes" -ForegroundColor Green
    }
}

# 4. Summary from surefire reports
Write-Host "==> test summary" -ForegroundColor Cyan
$total = 0
$failures = 0
foreach ($module in @("hm-api", "order-service", "agent-service")) {
    $reports = Get-ChildItem "$module\target\surefire-reports\TEST-*.xml" -ErrorAction SilentlyContinue
    if (-not $reports) { continue }
    $moduleTests = 0
    $moduleFailures = 0
    foreach ($report in $reports) {
        [xml]$xml = Get-Content $report
        $moduleTests += [int]$xml.testsuite.tests
        $moduleFailures += [int]$xml.testsuite.failures + [int]$xml.testsuite.errors
    }
    $total += $moduleTests
    $failures += $moduleFailures
    $color = if ($moduleFailures -eq 0) { "Green" } else { "Red" }
    Write-Host ("  {0,-15} Tests run: {1,4}  Failures/Errors: {2}" -f $module, $moduleTests, $moduleFailures) -ForegroundColor $color
}
Write-Host ("==> TOTAL Tests run: {0}, Failures/Errors: {1}" -f $total, $failures) -ForegroundColor Cyan

if ($failures -eq 0) {
    Write-Host "[OK] All offline unit tests passed. Next: infrastructure integration phase (see offline-test-runbook.md section 5)." -ForegroundColor Green
} else {
    Write-Host "[FAILED] Some tests failed. Paste the failure section back to the session." -ForegroundColor Red
    exit 1
}
