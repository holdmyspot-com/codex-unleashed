# Appends one line of memory, commit and paging figures to the output file every 10 seconds until the stop file exists,
# so a test run's evidence shows whether paging slowed it as CPU starvation would.
param(
  [Parameter(Mandatory = $true)][string]$Output,
  [Parameter(Mandatory = $true)][string]$StopFile
)

$ErrorActionPreference = 'Continue'
while (-not (Test-Path -LiteralPath $StopFile)) {
  $os = Get-CimInstance Win32_OperatingSystem
  $memory = Get-CimInstance Win32_PerfFormattedData_PerfOS_Memory
  $pageFile = (@(Get-CimInstance Win32_PageFileUsage | ForEach-Object { "$($_.CurrentUsage)/$($_.AllocatedBaseSize)" }) -join ',')
  $line = '{0} free_mb={1} total_mb={2} free_virtual_mb={3} total_virtual_mb={4} pagefile_used_of_allocated_mb={5} pages_per_sec={6} page_reads_per_sec={7} page_writes_per_sec={8}' -f
    [DateTime]::UtcNow.ToString('o'),
    [math]::Round($os.FreePhysicalMemory / 1024),
    [math]::Round($os.TotalVisibleMemorySize / 1024),
    [math]::Round($os.FreeVirtualMemory / 1024),
    [math]::Round($os.TotalVirtualMemorySize / 1024),
    $pageFile,
    $memory.PagesPersec,
    $memory.PageReadsPersec,
    $memory.PageWritesPersec
  Add-Content -LiteralPath $Output -Value $line
  Start-Sleep -Seconds 10
}
