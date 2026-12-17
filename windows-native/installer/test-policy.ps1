param(
    [Parameter(Mandatory = $true)][string]$Library,
    [Parameter(Mandatory = $true)][string]$Fixtures
)
$ErrorActionPreference = "Stop"
$path = (Resolve-Path -LiteralPath $Library).Path
$source = @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public static class PolicyFixtureBridge {
    [DllImport(@"NATIVE_LIBRARY", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr tf_client_policy([MarshalAs(UnmanagedType.LPUTF8Str)] string input);
    [DllImport(@"NATIVE_LIBRARY", CallingConvention = CallingConvention.Cdecl)]
    private static extern void tf_core_free_string(IntPtr value);
    public static string Call(string input) {
        var result = tf_client_policy(input);
        if (result == IntPtr.Zero) throw new InvalidOperationException("No native result");
        try {
            int length = 0;
            while (Marshal.ReadByte(result, length) != 0) length++;
            var data = new byte[length];
            Marshal.Copy(result, data, 0, length);
            return Encoding.UTF8.GetString(data);
        } finally { tf_core_free_string(result); }
    }
}
'@
Add-Type -TypeDefinition $source.Replace("NATIVE_LIBRARY", $path.Replace('"', '""'))
$count = 0
$vectors = Get-Content -Encoding UTF8 -Raw -LiteralPath $Fixtures | ConvertFrom-Json
foreach ($case in $vectors) {
    $actual = [PolicyFixtureBridge]::Call((ConvertTo-Json -InputObject $case.request -Depth 8 -Compress)) | ConvertFrom-Json
    if ($case.error) {
        if ($actual.ok) { throw "Expected policy rejection: $($case.name)" }
    } else {
        if (-not $actual.ok) { throw "Policy rejected fixture: $($case.name)" }
        $expected = ConvertTo-Json -InputObject $case.expected -Depth 8 -Compress
        $received = ConvertTo-Json -InputObject $actual.data -Depth 8 -Compress
        if ($case.expected -is [PSCustomObject]) {
            foreach ($property in $case.expected.PSObject.Properties) {
                if ($actual.data.($property.Name) -cne $property.Value) {
                    throw "Policy field mismatch: $($case.name) / $($property.Name)"
                }
            }
        } elseif ($expected -cne $received) {
            throw "Policy result mismatch: $($case.name)"
        }
    }
    $count++
}
"Windows tf-core C ABI: $count shared policy cases passed"
