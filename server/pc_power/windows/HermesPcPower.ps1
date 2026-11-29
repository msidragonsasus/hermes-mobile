[CmdletBinding(DefaultParameterSetName = 'Server')]
param(
    [Parameter(ParameterSetName = 'Server', Mandatory = $true)][string]$ListenAddress,
    [Parameter(ParameterSetName = 'Server', Mandatory = $true)][string]$AllowedClient,
    [Parameter(ParameterSetName = 'Server', Mandatory = $true)][string]$TokenFile,
    [Parameter(ParameterSetName = 'Server', Mandatory = $true)][string]$OperationFile,
    [Parameter(ParameterSetName = 'Server')][ValidateRange(1, 65535)][int]$Port = 9120,
    [Parameter(ParameterSetName = 'DisplayOff', Mandatory = $true)][switch]$DisplayOffOnly
)

$ErrorActionPreference = 'Stop'

Add-Type @'
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

public static class HermesPowerState {
    [StructLayout(LayoutKind.Sequential, Pack = 4)]
    private struct TokenPrivileges {
        public uint Count;
        public long Luid;
        public uint Attributes;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct STARTUPINFOW {
        public int cb;
        public string lpReserved;
        public string lpDesktop;
        public string lpTitle;
        public int dwX;
        public int dwY;
        public int dwXSize;
        public int dwYSize;
        public int dwXCountChars;
        public int dwYCountChars;
        public int dwFillAttribute;
        public int dwFlags;
        public short wShowWindow;
        public short cbReserved2;
        public IntPtr lpReserved2;
        public IntPtr hStdInput;
        public IntPtr hStdOutput;
        public IntPtr hStdError;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PROCESS_INFORMATION {
        public IntPtr hProcess;
        public IntPtr hThread;
        public uint dwProcessId;
        public uint dwThreadId;
    }

    [DllImport("kernel32.dll")]
    private static extern IntPtr GetCurrentProcess();
    [DllImport("kernel32.dll")]
    private static extern uint GetCurrentProcessId();
    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool ProcessIdToSessionId(uint processId, out uint sessionId);
    [DllImport("kernel32.dll")]
    private static extern uint WTSGetActiveConsoleSessionId();
    [DllImport("kernel32.dll")]
    private static extern bool CloseHandle(IntPtr handle);
    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern uint WaitForSingleObject(IntPtr handle, uint milliseconds);
    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetExitCodeProcess(IntPtr process, out uint exitCode);
    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool TerminateProcess(IntPtr process, uint exitCode);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool OpenProcessToken(IntPtr process, uint access, out IntPtr token);
    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool LookupPrivilegeValue(string system, string name, out long luid);
    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool AdjustTokenPrivileges(IntPtr token, bool disableAll, ref TokenPrivileges privileges,
        uint length, IntPtr previous, IntPtr required);
    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool DuplicateTokenEx(IntPtr existingToken, uint desiredAccess, IntPtr tokenAttributes,
        int impersonationLevel, int tokenType, out IntPtr newToken);
    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool SetTokenInformation(IntPtr tokenHandle, int tokenInformationClass,
        ref uint tokenInformation, int tokenInformationLength);
    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool CreateProcessAsUserW(IntPtr token, string applicationName, StringBuilder commandLine,
        IntPtr processAttributes, IntPtr threadAttributes, bool inheritHandles, uint creationFlags,
        IntPtr environment, string currentDirectory, ref STARTUPINFOW startupInfo,
        out PROCESS_INFORMATION processInformation);

    [DllImport("powrprof.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.U1)]
    public static extern bool SetSuspendState([MarshalAs(UnmanagedType.U1)] bool hibernate,
        [MarshalAs(UnmanagedType.U1)] bool forceCritical, [MarshalAs(UnmanagedType.U1)] bool disableWakeEvent);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr OpenInputDesktop(uint flags, bool inherit, uint desiredAccess);
    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetThreadDesktop(IntPtr desktop);
    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool CloseDesktop(IntPtr desktop);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateWindowExW(uint exStyle, string className, string windowName, uint style,
        int x, int y, int width, int height, IntPtr parent, IntPtr menu, IntPtr instance, IntPtr param);
    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool DestroyWindow(IntPtr hwnd);
    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr SendMessageTimeoutW(IntPtr hwnd, uint msg, UIntPtr wParam, IntPtr lParam,
        uint flags, uint timeout, out UIntPtr result);

    private static int EnablePrivilege(string name) {
        IntPtr token;
        if (!OpenProcessToken(GetCurrentProcess(), 0x20 | 0x8, out token)) return Marshal.GetLastWin32Error();
        try {
            long luid;
            if (!LookupPrivilegeValue(null, name, out luid)) return Marshal.GetLastWin32Error();
            var privileges = new TokenPrivileges { Count = 1, Luid = luid, Attributes = 2 };
            if (!AdjustTokenPrivileges(token, false, ref privileges, 0, IntPtr.Zero, IntPtr.Zero))
                return Marshal.GetLastWin32Error();
            return Marshal.GetLastWin32Error(); // Includes ERROR_NOT_ALL_ASSIGNED despite a nonzero return.
        } finally { CloseHandle(token); }
    }

    public static int EnableShutdownPrivilege() {
        return EnablePrivilege("SeShutdownPrivilege");
    }

    public static int CheckDisplayOffCapability() {
        uint sessionId;
        if (!ProcessIdToSessionId(GetCurrentProcessId(), out sessionId)) {
            return Marshal.GetLastWin32Error();
        }
        if (sessionId != 0) {
            return 0;
        }
        string[] privileges = new string[] {
            "SeTcbPrivilege",
            "SeAssignPrimaryTokenPrivilege",
            "SeIncreaseQuotaPrivilege"
        };
        for (int i = 0; i < privileges.Length; i++) {
            int err = EnablePrivilege(privileges[i]);
            if (err != 0) return err;
        }
        return 0;
    }

    public static int TurnOffDisplayInCurrentSession() {
        IntPtr desk = OpenInputDesktop(0, false, 0x0083);
        try {
            if (desk != IntPtr.Zero) {
                SetThreadDesktop(desk);
            }
            IntPtr hwnd = CreateWindowExW(
                0, "STATIC", "", 0, 0, 0, 0, 0,
                IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero
            );
            if (hwnd == IntPtr.Zero) {
                int err = Marshal.GetLastWin32Error();
                return err != 0 ? err : 1;
            }
            try {
                UIntPtr result;
                IntPtr sent = SendMessageTimeoutW(
                    hwnd, 0x0112, (UIntPtr)0xF170, (IntPtr)2, 0x0002, 3000, out result
                );
                if (sent == IntPtr.Zero) {
                    int err = Marshal.GetLastWin32Error();
                    return err != 0 ? err : 1;
                }
                Thread.Sleep(250);
                return 0;
            } finally {
                DestroyWindow(hwnd);
            }
        } finally {
            if (desk != IntPtr.Zero) {
                CloseDesktop(desk);
            }
        }
    }

    public static int TurnOffDisplay(string scriptPath) {
        if (string.IsNullOrEmpty(scriptPath)) return 87;
        uint activeSession = WTSGetActiveConsoleSessionId();
        if (activeSession == 0xFFFFFFFF) return -2;
        uint currentSession;
        if (ProcessIdToSessionId(GetCurrentProcessId(), out currentSession) && currentSession == activeSession) {
            return TurnOffDisplayInCurrentSession();
        }
        int capErr = CheckDisplayOffCapability();
        if (capErr != 0) return capErr;

        IntPtr currentToken = IntPtr.Zero;
        IntPtr dupToken = IntPtr.Zero;
        if (!OpenProcessToken(GetCurrentProcess(), 0x02000000, out currentToken)) {
            int err = Marshal.GetLastWin32Error();
            return err != 0 ? err : 1;
        }
        try {
            if (!DuplicateTokenEx(currentToken, 0x02000000, IntPtr.Zero, 2, 1, out dupToken)) {
                int err = Marshal.GetLastWin32Error();
                return err != 0 ? err : 1;
            }
            if (!SetTokenInformation(dupToken, 12, ref activeSession, 4)) {
                int err = Marshal.GetLastWin32Error();
                return err != 0 ? err : 1;
            }
            string psExe = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.System),
                @"WindowsPowerShell\v1.0\powershell.exe"
            );
            StringBuilder cmd = new StringBuilder();
            cmd.Append('"').Append(psExe).Append('"');
            cmd.Append(" -NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File \"");
            cmd.Append(scriptPath).Append("\" -DisplayOffOnly");

            STARTUPINFOW si = new STARTUPINFOW();
            si.cb = Marshal.SizeOf(typeof(STARTUPINFOW));
            si.lpDesktop = @"winsta0\default";
            si.dwFlags = 0x1;
            si.wShowWindow = 0;

            PROCESS_INFORMATION pi;
            if (!CreateProcessAsUserW(
                dupToken, psExe, cmd, IntPtr.Zero, IntPtr.Zero, false,
                0x08000000, IntPtr.Zero, null, ref si, out pi
            )) {
                int err = Marshal.GetLastWin32Error();
                return err != 0 ? err : 1;
            }
            try {
                uint wait = WaitForSingleObject(pi.hProcess, 8000);
                if (wait != 0) {
                    TerminateProcess(pi.hProcess, 1);
                    return 1460;
                }
                uint exitCode;
                if (!GetExitCodeProcess(pi.hProcess, out exitCode)) {
                    int err = Marshal.GetLastWin32Error();
                    return err != 0 ? err : 1;
                }
                return (int)exitCode;
            } finally {
                if (pi.hThread != IntPtr.Zero) CloseHandle(pi.hThread);
                if (pi.hProcess != IntPtr.Zero) CloseHandle(pi.hProcess);
            }
        } finally {
            if (dupToken != IntPtr.Zero) CloseHandle(dupToken);
            if (currentToken != IntPtr.Zero) CloseHandle(currentToken);
        }
    }
}
'@

if ($DisplayOffOnly) {
    exit ([HermesPowerState]::TurnOffDisplayInCurrentSession())
}

if (-not [System.Net.IPAddress]::TryParse($ListenAddress, [ref]([System.Net.IPAddress]$null))) {
    throw 'ListenAddress must be an IP address.'
}
if (-not [System.Net.IPAddress]::TryParse($AllowedClient, [ref]([System.Net.IPAddress]$null))) {
    throw 'AllowedClient must be an IP address.'
}

$token = (Get-Content -LiteralPath $TokenFile -Raw -Encoding UTF8).Trim()
if ($token.Length -lt 32 -or $token.Length -gt 256 -or $token -match '\s') {
    throw 'Token file is invalid.'
}
$completedOperations = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
if (Test-Path -LiteralPath $OperationFile) {
    Get-Content -LiteralPath $OperationFile -Encoding UTF8 | Select-Object -Last 256 | ForEach-Object {
        if ($_ -match '^[0-9a-fA-F]{8}-[0-9a-fA-F-]{27,40}$') { [void]$completedOperations.Add($_) }
    }
}

$powerError = [HermesPowerState]::EnableShutdownPrivilege()
$displayOffError = [HermesPowerState]::CheckDisplayOffCapability()
$statusFile = "$OperationFile.status.json"
$lastOperation = $null
if (Test-Path -LiteralPath $statusFile) {
    $lastOperation = Get-Content -LiteralPath $statusFile -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($lastOperation.state -eq 'pending') {
        $lastOperation.state = 'unknown' # A restart must never replay a previously accepted request.
    }
}
$displayOffStatusFile = "$OperationFile.display-off.status.json"
$lastDisplayOffOperation = $null
if (Test-Path -LiteralPath $displayOffStatusFile) {
    $lastDisplayOffOperation = Get-Content -LiteralPath $displayOffStatusFile -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($lastDisplayOffOperation.state -eq 'pending') {
        $lastDisplayOffOperation.state = 'unknown'
    }
}

function Write-OperationStatusFile([string]$Path, [string]$Id, [string]$State, [int]$NativeError = 0) {
    $record = @{ operation_id = $Id; state = $State; native_error = $NativeError }
    $json = $record | ConvertTo-Json -Compress
    [IO.File]::WriteAllText("$Path.tmp", $json, [Text.UTF8Encoding]::new($false))
    Move-Item -LiteralPath "$Path.tmp" -Destination $Path -Force
    return $record
}

function Save-OperationStatus([string]$Id, [string]$State, [int]$NativeError = 0) {
    $script:lastOperation = Write-OperationStatusFile $statusFile $Id $State $NativeError
}

function Save-DisplayOffStatus([string]$Id, [string]$State, [int]$NativeError = 0) {
    $script:lastDisplayOffOperation = Write-OperationStatusFile $displayOffStatusFile $Id $State $NativeError
}

function Test-FixedTimeToken([string]$Actual, [string]$Expected) {
    $actualBytes = [System.Text.Encoding]::UTF8.GetBytes($Actual)
    $expectedBytes = [System.Text.Encoding]::UTF8.GetBytes($Expected)
    if ($actualBytes.Length -ne $expectedBytes.Length) { return $false }
    $difference = 0
    for ($index = 0; $index -lt $actualBytes.Length; $index++) {
        $difference = $difference -bor ($actualBytes[$index] -bxor $expectedBytes[$index])
    }
    return $difference -eq 0
}

function Write-HttpResponse($Stream, [int]$Status, [string]$Reason, [hashtable]$Payload) {
    $body = [System.Text.Encoding]::UTF8.GetBytes(($Payload | ConvertTo-Json -Compress))
    $head = [System.Text.Encoding]::ASCII.GetBytes(
        "HTTP/1.1 $Status $Reason`r`nContent-Type: application/json; charset=utf-8`r`nContent-Length: $($body.Length)`r`nConnection: close`r`n`r`n"
    )
    $Stream.Write($head, 0, $head.Length)
    $Stream.Write($body, 0, $body.Length)
    $Stream.Flush()
}

# Tailscale may acquire its address after the startup task has already started.
for ($attempt = 0; ; $attempt++) {
    $listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Parse($ListenAddress), $Port)
    try { $listener.Start(); break } catch {
        $listener.Stop()
        if ($attempt -ge 29) { throw }
        Start-Sleep -Seconds 2
    }
}
try {
    while ($true) {
        $client = $listener.AcceptTcpClient()
        try {
            $client.ReceiveTimeout = 5000
            $client.SendTimeout = 5000
            $remoteAddress = ([System.Net.IPEndPoint]$client.Client.RemoteEndPoint).Address.ToString()
            $stream = $client.GetStream()
            if ($remoteAddress -ne $AllowedClient) {
                Write-HttpResponse $stream 403 'Forbidden' @{ error = 'forbidden' }
                continue
            }

            $reader = [System.IO.StreamReader]::new($stream, [System.Text.Encoding]::ASCII, $false, 1024, $true)
            $requestLine = $reader.ReadLine()
            if ($null -eq $requestLine -or $requestLine.Length -gt 256) {
                Write-HttpResponse $stream 400 'Bad Request' @{ error = 'invalid_request' }
                continue
            }
            $headers = @{}
            $headerBytes = $requestLine.Length
            for ($lineCount = 0; $lineCount -lt 40; $lineCount++) {
                $line = $reader.ReadLine()
                if ($null -eq $line) { break }
                $headerBytes += $line.Length
                if ($headerBytes -gt 8192) { throw 'Headers too large.' }
                if ($line.Length -eq 0) { break }
                $separator = $line.IndexOf(':')
                if ($separator -gt 0) {
                    $headers[$line.Substring(0, $separator).Trim().ToLowerInvariant()] = $line.Substring($separator + 1).Trim()
                }
            }

            $parts = $requestLine.Split(' ')
            if ($parts.Length -ne 3 -or $parts[1] -notin @('/health', '/sleep', '/display-off')) {
                Write-HttpResponse $stream 404 'Not Found' @{ error = 'not_found' }
                continue
            }
            $authorization = [string]$headers['authorization']
            if (-not $authorization.StartsWith('Bearer ') -or -not (Test-FixedTimeToken $authorization.Substring(7) $token)) {
                Write-HttpResponse $stream 401 'Unauthorized' @{ error = 'unauthorized' }
                continue
            }
            if ($parts[0] -eq 'GET' -and $parts[1] -eq '/health') {
                Write-HttpResponse $stream 200 'OK' @{
                    ready = ($powerError -eq 0)
                    error = $(if ($powerError -ne 0) { 'shutdown_privilege_missing' } else { $null })
                    last_operation = $lastOperation
                    display_off_ready = ($displayOffError -eq 0)
                    display_off_error = $(if ($displayOffError -ne 0) { 'display_privilege_missing' } else { $null })
                    last_display_off = $lastDisplayOffOperation
                }
                continue
            }
            if ($parts[0] -ne 'POST' -or $parts[1] -notin @('/sleep', '/display-off')) {
                Write-HttpResponse $stream 405 'Method Not Allowed' @{ error = 'method_not_allowed' }
                continue
            }
            $contentLength = 0
            if (-not [int]::TryParse([string]$headers['content-length'], [ref]$contentLength) -or $contentLength -lt 2 -or $contentLength -gt 1024) {
                Write-HttpResponse $stream 400 'Bad Request' @{ error = 'invalid_length' }
                continue
            }
            $characters = New-Object char[] $contentLength
            $read = 0
            while ($read -lt $contentLength) {
                $count = $reader.Read($characters, $read, $contentLength - $read)
                if ($count -le 0) { break }
                $read += $count
            }
            if ($read -ne $contentLength) {
                Write-HttpResponse $stream 400 'Bad Request' @{ error = 'incomplete_body' }
                continue
            }
            try { $payload = (-join $characters) | ConvertFrom-Json } catch { $payload = $null }
            $operationId = [string]$payload.operation_id
            if ($operationId -notmatch '^[0-9a-fA-F]{8}-[0-9a-fA-F-]{27,40}$') {
                Write-HttpResponse $stream 400 'Bad Request' @{ error = 'invalid_operation_id' }
                continue
            }

            if ($parts[1] -eq '/display-off') {
                if ($completedOperations.Contains($operationId)) {
                    if ($null -ne $lastDisplayOffOperation -and
                        $lastDisplayOffOperation.operation_id -eq $operationId -and
                        $lastDisplayOffOperation.state -eq 'failed') {
                        Write-HttpResponse $stream 409 'Conflict' @{ error = 'display_off_failed'; accepted = $false }
                        continue
                    }
                    Write-HttpResponse $stream 200 'OK' @{ accepted = $true; operation_id = $operationId; duplicate = $true }
                    continue
                }
                if ($displayOffError -ne 0) {
                    Write-HttpResponse $stream 503 'Service Unavailable' @{ error = 'display_privilege_missing' }
                    continue
                }
                Save-DisplayOffStatus $operationId 'pending'
                Add-Content -LiteralPath $OperationFile -Value $operationId -Encoding UTF8
                [void]$completedOperations.Add($operationId)

                $nativeError = [HermesPowerState]::TurnOffDisplay($PSCommandPath)
                if ($nativeError -eq 0) {
                    Save-DisplayOffStatus $operationId 'completed' 0
                    Write-HttpResponse $stream 200 'OK' @{ accepted = $true; operation_id = $operationId }
                } elseif ($nativeError -eq -2) {
                    Save-DisplayOffStatus $operationId 'failed' $nativeError
                    Write-HttpResponse $stream 409 'Conflict' @{
                        error = 'display_off_no_session'
                        accepted = $false
                        operation_id = $operationId
                    }
                } else {
                    Save-DisplayOffStatus $operationId 'failed' $nativeError
                    Write-HttpResponse $stream 500 'Internal Server Error' @{
                        error = 'display_off_failed'
                        accepted = $false
                        operation_id = $operationId
                    }
                }
                continue
            }

            if ($completedOperations.Contains($operationId)) {
                if ($lastOperation.operation_id -eq $operationId -and $lastOperation.state -eq 'failed') {
                    Write-HttpResponse $stream 409 'Conflict' @{ error = 'sleep_failed'; accepted = $false }
                    continue
                }
                Write-HttpResponse $stream 202 'Accepted' @{ accepted = $true; operation_id = $operationId; duplicate = $true }
                continue
            }
            if ($powerError -ne 0) {
                Write-HttpResponse $stream 503 'Service Unavailable' @{ error = 'shutdown_privilege_missing' }
                continue
            }
            Save-OperationStatus $operationId 'pending'
            Add-Content -LiteralPath $OperationFile -Value $operationId -Encoding UTF8
            [void]$completedOperations.Add($operationId)

            Write-HttpResponse $stream 202 'Accepted' @{ accepted = $true; operation_id = $operationId }
            $client.Close()
            Start-Sleep -Milliseconds 750
            try {
                if (-not [HermesPowerState]::SetSuspendState($false, $false, $false)) {
                    $nativeError = [Runtime.InteropServices.Marshal]::GetLastWin32Error()
                    Save-OperationStatus $operationId 'failed' $nativeError
                } else {
                    Save-OperationStatus $operationId 'resumed'
                }
            } catch {
                Save-OperationStatus $operationId 'failed' -1
            }
        } catch {
            try { Write-HttpResponse $client.GetStream() 500 'Internal Server Error' @{ error = 'request_failed' } } catch {}
        } finally {
            $client.Dispose()
        }
    }
} finally {
    $listener.Stop()
}
