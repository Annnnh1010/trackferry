using System.Text.Json;

namespace TrackFerry.CoreBridge.Native;

public static class ReleaseVerifier
{
    public static bool VerifyMetadata(string version, string platform, string hash, string signature)
    {
        if (!TfCoreNative.IsAvailable) return false;
        try { return TfCoreNative.tf_verify_release(version, platform, hash, signature) == 1; }
        catch (EntryPointNotFoundException) { return false; }
    }

    public static bool VerifyFile(string path, string hash)
    {
        if (!TfCoreNative.IsAvailable) return false;
        try
        {
            var pointer = TfCoreNative.tf_sha256_file(path);
            using var result = JsonDocument.Parse(TfCoreNative.ConsumeJsonString(pointer));
            return result.RootElement.TryGetProperty("data", out var computed) &&
                string.Equals(computed.GetString(), hash, StringComparison.Ordinal);
        }
        catch (Exception error) when (error is EntryPointNotFoundException or JsonException) { return false; }
    }
}
