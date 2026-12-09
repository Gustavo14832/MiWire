#Requires -Version 5.1
[CmdletBinding(SupportsShouldProcess)]
param(
    [ValidateSet('Status', 'Apply', 'Restore')]
    [string] $Action = 'Status'
)

$ErrorActionPreference = 'Stop'
$serviceName = 'GraphicsPerfSvc'
if (-not ('MiWire.GraphicsPerfTrigger' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;

namespace MiWire {
    public static class GraphicsPerfTrigger {
        private const uint TriggerInfoLevel = 8;
        private const uint CustomSystemStateChange = 7;
        private const uint StartServiceAction = 1;
        private const uint BinaryData = 1;
        private const uint QueryConfig = 1;
        private const uint ChangeConfig = 2;
        private const uint StartService = 16;
        private static readonly Guid Subtype = new Guid("2d7a2816-0c5e-45fc-9ce7-570e5ecde9c9");
        private static readonly byte[] Payload = { 0x75, 0x78, 0xbc, 0xa3, 0x29, 0x16, 0xc6, 0x41 };

        [StructLayout(LayoutKind.Sequential)]
        private struct TriggerInfo {
            public uint Count;
            public IntPtr Triggers;
            public IntPtr Reserved;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct Trigger {
            public uint Type;
            public uint Action;
            public IntPtr Subtype;
            public uint Count;
            public IntPtr Items;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct TriggerData {
            public uint Type;
            public uint Length;
            public IntPtr Data;
        }

        [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern IntPtr OpenSCManager(string machine, string database, uint access);
        [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern IntPtr OpenService(IntPtr manager, string name, uint access);
        [DllImport("advapi32.dll", SetLastError = true)]
        private static extern bool CloseServiceHandle(IntPtr handle);
        [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern bool QueryServiceConfig2(IntPtr service, uint level, IntPtr buffer, uint size, out uint needed);
        [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern bool ChangeServiceConfig2(IntPtr service, uint level, ref TriggerInfo info);

        public static bool IsRegistered() {
            return UseService(false, ReadTrigger);
        }

        // Returns true only if a change was made. An unknown configuration always fails closed.
        public static bool SetRegistered(bool registered) {
            return UseService(true, delegate(IntPtr service) {
                if (ReadTrigger(service) == registered) return false;
                WriteTrigger(service, registered);
                if (ReadTrigger(service) != registered) {
                    throw new InvalidOperationException("Service trigger verification failed.");
                }
                return true;
            });
        }

        private static bool UseService(bool change, Func<IntPtr, bool> operation) {
            const uint connect = 1;
            IntPtr manager = OpenSCManager(null, null, connect);
            if (manager == IntPtr.Zero) throw new Win32Exception();
            try {
                uint access = change ? QueryConfig | ChangeConfig | StartService : QueryConfig;
                IntPtr service = OpenService(manager, "GraphicsPerfSvc", access);
                if (service == IntPtr.Zero) throw new Win32Exception();
                try { return operation(service); }
                finally { CloseServiceHandle(service); }
            } finally {
                CloseServiceHandle(manager);
            }
        }

        private static bool ReadTrigger(IntPtr service) {
            uint needed;
            QueryServiceConfig2(service, TriggerInfoLevel, IntPtr.Zero, 0, out needed);
            const int insufficientBuffer = 122;
            if (Marshal.GetLastWin32Error() != insufficientBuffer || needed < Marshal.SizeOf(typeof(TriggerInfo))) {
                throw new Win32Exception();
            }
            IntPtr buffer = Marshal.AllocHGlobal(checked((int)needed));
            try {
                if (!QueryServiceConfig2(service, TriggerInfoLevel, buffer, needed, out needed)) throw new Win32Exception();
                TriggerInfo info = Read<TriggerInfo>(buffer);
                if (info.Count == 0) return false;
                if (info.Count == 1 && info.Triggers != IntPtr.Zero) {
                    Trigger trigger = Read<Trigger>(info.Triggers);
                    if (trigger.Type == CustomSystemStateChange && trigger.Action == StartServiceAction &&
                        trigger.Subtype != IntPtr.Zero && Read<Guid>(trigger.Subtype) == Subtype &&
                        trigger.Count == 1 && trigger.Items != IntPtr.Zero) {
                        TriggerData item = Read<TriggerData>(trigger.Items);
                        if (item.Type == BinaryData && item.Length == Payload.Length && item.Data != IntPtr.Zero) {
                            byte[] actual = new byte[Payload.Length];
                            Marshal.Copy(item.Data, actual, 0, actual.Length);
                            if (BitConverter.ToString(actual) == BitConverter.ToString(Payload)) return true;
                        }
                    }
                }
                throw new InvalidOperationException("The service has a different trigger configuration. No change was made.");
            } finally {
                Marshal.FreeHGlobal(buffer);
            }
        }

        private static void WriteTrigger(IntPtr service, bool registered) {
            TriggerInfo info = new TriggerInfo();
            IntPtr subtype = IntPtr.Zero, bytes = IntPtr.Zero, item = IntPtr.Zero, trigger = IntPtr.Zero;
            try {
                if (registered) {
                    subtype = Pack(Subtype);
                    bytes = Marshal.AllocHGlobal(Payload.Length);
                    Marshal.Copy(Payload, 0, bytes, Payload.Length);
                    item = Pack(new TriggerData { Type = BinaryData, Length = (uint)Payload.Length, Data = bytes });
                    trigger = Pack(new Trigger {
                        Type = CustomSystemStateChange, Action = StartServiceAction,
                        Subtype = subtype, Count = 1, Items = item
                    });
                    info.Count = 1;
                    info.Triggers = trigger;
                }
                if (!ChangeServiceConfig2(service, TriggerInfoLevel, ref info)) throw new Win32Exception();
            } finally {
                Marshal.FreeHGlobal(trigger);
                Marshal.FreeHGlobal(item);
                Marshal.FreeHGlobal(bytes);
                Marshal.FreeHGlobal(subtype);
            }
        }

        private static T Read<T>(IntPtr pointer) {
            return (T)Marshal.PtrToStructure(pointer, typeof(T));
        }

        private static IntPtr Pack<T>(T value) {
            IntPtr pointer = Marshal.AllocHGlobal(Marshal.SizeOf(typeof(T)));
            Marshal.StructureToPtr(value, pointer, false);
            return pointer;
        }
    }
}
'@
}

$registered = [MiWire.GraphicsPerfTrigger]::IsRegistered()
$service = Get-Service -Name $serviceName
if ($Action -eq 'Status') {
    [pscustomobject]@{ Service = $service.Name; Status = $service.Status; StartType = $service.StartType; AutomaticTrigger = $registered }
    return
}
if ($service.StartType -ne 'Manual') {
    throw 'Expected GraphicsPerfSvc to use Manual startup.'
}
if ($Action -eq 'Restore') {
    if ($registered) {
        Write-Output 'The original trigger is already registered.'
    } elseif ($PSCmdlet.ShouldProcess($serviceName, 'Restore the measured Windows trigger')) {
        [void][MiWire.GraphicsPerfTrigger]::SetRegistered($true)
        Write-Output 'Restored the original automatic trigger.'
    }
    return
}
if (-not $registered) {
    Write-Output 'The automatic trigger is already absent.'
    return
}
if (-not $PSCmdlet.ShouldProcess($serviceName, 'Back up and remove the measured automatic trigger')) {
    return
}

$backupDir = Join-Path $env:LOCALAPPDATA 'MiWire\GraphicsPerfSvc'
New-Item -ItemType Directory -Path $backupDir -Force | Out-Null
$backup = Join-Path $backupDir ('TriggerInfo-{0:yyyyMMdd-HHmmss-fffffff}.reg' -f (Get-Date))
$null = & reg.exe export 'HKLM\SYSTEM\CurrentControlSet\Services\GraphicsPerfSvc\TriggerInfo' $backup
if ($LASTEXITCODE -ne 0) { throw 'Could not export the service trigger backup.' }
if ([MiWire.GraphicsPerfTrigger]::SetRegistered($false)) {
    try {
        Stop-Service -Name $serviceName
    } catch {
        [void][MiWire.GraphicsPerfTrigger]::SetRegistered($true)
        throw
    }
}
Write-Output "Removed the automatic trigger. Backup saved to $backup"
