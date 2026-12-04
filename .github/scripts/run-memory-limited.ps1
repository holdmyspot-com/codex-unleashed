# Runs a bash script in a Windows job object whose JobMemoryLimit is the commit limit less ReserveMiB, for
# run-memory-limited.sh. Samples the job's memory to the log, and writes "out-of-memory <details>" to Result when the
# job's peak reached the limit, or "ok" otherwise. Exits with the script's exit code.
#
# PowerShell 7 prepends its own module directories to PSModulePath, and the script's processes inherit that. Windows
# PowerShell 5.1 then fails to load its built-in modules from them ("Get-Acl : The 'Get-Acl' command was found in the
# module 'Microsoft.PowerShell.Security', but the module could not be loaded"), which failed codex-uds' ACL tests in run
# 47325300678. OriginalPSModulePath is the caller's PSModulePath, which the script's processes get back; when it is
# empty, they get none.
param(
  [Parameter(Mandatory)] [string] $Shell,
  [Parameter(Mandatory)] [string] $Script,
  [Parameter(Mandatory)] [int] $ReserveMiB,
  [Parameter(Mandatory)] [int] $SampleSeconds,
  [Parameter(Mandatory)] [string] $Result,
  [string] $OriginalPSModulePath = ''
)
$ErrorActionPreference = 'Stop'
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class MemoryJob {
  [StructLayout(LayoutKind.Sequential)]
  public struct BasicLimit {
    public long PerProcessUserTimeLimit; public long PerJobUserTimeLimit; public uint LimitFlags;
    public UIntPtr MinimumWorkingSetSize; public UIntPtr MaximumWorkingSetSize; public uint ActiveProcessLimit;
    public UIntPtr Affinity; public uint PriorityClass; public uint SchedulingClass;
  }
  [StructLayout(LayoutKind.Sequential)]
  public struct IoCounters {
    public ulong ReadOperationCount; public ulong WriteOperationCount; public ulong OtherOperationCount;
    public ulong ReadTransferCount; public ulong WriteTransferCount; public ulong OtherTransferCount;
  }
  [StructLayout(LayoutKind.Sequential)]
  public struct ExtendedLimit {
    public BasicLimit Basic; public IoCounters Io; public UIntPtr ProcessMemoryLimit; public UIntPtr JobMemoryLimit;
    public UIntPtr PeakProcessMemoryUsed; public UIntPtr PeakJobMemoryUsed;
  }
  [DllImport("kernel32.dll", SetLastError = true)] public static extern IntPtr CreateJobObject(IntPtr a, string n);
  [DllImport("kernel32.dll", SetLastError = true)]
  public static extern bool SetInformationJobObject(IntPtr j, int c, ref ExtendedLimit i, uint l);
  [DllImport("kernel32.dll", SetLastError = true)]
  public static extern bool QueryInformationJobObject(IntPtr j, int c, ref ExtendedLimit i, uint l, IntPtr r);
  [DllImport("kernel32.dll", SetLastError = true)] public static extern bool AssignProcessToJobObject(IntPtr j, IntPtr p);
  const int Extended = 9;
  const uint JobMemory = 0x200;
  public static IntPtr Create(ulong limit) {
    IntPtr job = CreateJobObject(IntPtr.Zero, null);
    if (job == IntPtr.Zero) throw new System.ComponentModel.Win32Exception();
    ExtendedLimit info = new ExtendedLimit();
    info.Basic.LimitFlags = JobMemory;
    info.JobMemoryLimit = new UIntPtr(limit);
    if (!SetInformationJobObject(job, Extended, ref info, (uint)Marshal.SizeOf(info)))
      throw new System.ComponentModel.Win32Exception();
    return job;
  }
  public static ulong Peak(IntPtr job) {
    ExtendedLimit info = new ExtendedLimit();
    if (!QueryInformationJobObject(job, Extended, ref info, (uint)Marshal.SizeOf(info), IntPtr.Zero))
      throw new System.ComponentModel.Win32Exception();
    return info.PeakJobMemoryUsed.ToUInt64();
  }
}
'@
$os = Get-CimInstance Win32_OperatingSystem
# TotalVirtualMemorySize is the commit limit (RAM plus page file) in KiB; the job limit counts committed memory.
$commitMiB = [long]($os.TotalVirtualMemorySize / 1024)
$limitMiB = $commitMiB - $ReserveMiB
Write-Output ("Memory limit: {0} MiB of a {1} MiB commit limit ({2} MiB RAM)" -f $limitMiB, $commitMiB,
  [long]($os.TotalVisibleMemorySize / 1024))
$job = [MemoryJob]::Create([ulong]$limitMiB * 1MB)
if ($OriginalPSModulePath -ne '') {
  $env:PSModulePath = $OriginalPSModulePath
} else {
  Remove-Item -Path Env:PSModulePath -ErrorAction SilentlyContinue
}
# Start the shell suspended is not available to Start-Process, so it is assigned at once after starting; the build's
# compiler processes start later and inherit the job.
$process = Start-Process -FilePath $Shell -ArgumentList ('"' + $Script + '"') -NoNewWindow -PassThru
$null = $process.Handle
if (-not [MemoryJob]::AssignProcessToJobObject($job, $process.Handle)) {
  throw [System.ComponentModel.Win32Exception]::new()
}
while (-not $process.WaitForExit($SampleSeconds * 1000)) {
  $free = (Get-CimInstance Win32_OperatingSystem).FreeVirtualMemory
  Write-Output ("memory-sample {0} peak={1}MiB commit-free={2}MiB" -f (Get-Date).ToUniversalTime().ToString('HH:mm:ss'),
    [long]([MemoryJob]::Peak($job) / 1MB), [long]($free / 1024))
}
$process.WaitForExit()
$peakMiB = [long]([MemoryJob]::Peak($job) / 1MB)
# An allocation past the limit fails rather than being reported, so a peak within 64 MiB of the limit is taken as
# having reached it.
if ($process.ExitCode -ne 0 -and $peakMiB -ge $limitMiB - 64) {
  Set-Content -Path $Result -Value ("out-of-memory the job reached its {0} MiB limit (peak {1} MiB)" -f $limitMiB, $peakMiB)
} else {
  Set-Content -Path $Result -Value 'ok'
}
exit $process.ExitCode
