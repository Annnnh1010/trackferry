using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.State;

internal static class QueueRules
{
    private static bool _native = TfCoreNative.IsAvailable;

    private static int Apply(int action, int count, int current, PlaybackMode mode, int argument, int flags, ulong seed)
    {
        if (_native)
        {
            try { return TfCoreNative.tf_queue_rule(action, count, current, (int)mode, argument, flags, seed); }
            catch (EntryPointNotFoundException) { _native = false; }
        }

        return action switch
        {
            0 when count <= 0 => -1,
            0 when current < 0 => 0,
            0 when mode == PlaybackMode.RepeatOne && flags == 0 => current,
            0 when current + 1 < count => current + 1,
            // 随机的列表已经真打乱过，往下按列表放，和列表循环一样
            0 when mode is PlaybackMode.RepeatAll or PlaybackMode.RepeatOne or PlaybackMode.Shuffle => 0,
            0 => -1,
            1 => count <= 0 ? -1 : current > 0 ? current - 1 : count - 1,
            2 => Math.Clamp(current + 1, 0, count),
            3 when current == argument => flags,
            3 when argument < current && current <= flags => current - 1,
            3 when flags <= current && current < argument => current + 1,
            4 when count <= 1 => -1,
            4 when argument < current => current - 1,
            4 => Math.Min(current, count - 2),
            5 => mode switch
            {
                PlaybackMode.Sequential => (int)PlaybackMode.RepeatAll,
                PlaybackMode.RepeatAll => (int)PlaybackMode.Shuffle,
                PlaybackMode.Shuffle => (int)PlaybackMode.RepeatOne,
                _ => (int)PlaybackMode.Sequential,
            },
            6 when count > 0 => Math.Clamp(argument, 0, count - 1),
            7 when argument >= 0 && argument < count => argument,
            6 or 7 => -1,
            _ => current,
        };
    }

    internal static int Next(int count, int current, PlaybackMode mode, bool manual, ulong seed) =>
        Apply(0, count, current, mode, 0, manual ? 1 : 0, seed);

    internal static int Previous(int count, int current) =>
        Apply(1, count, current, default, 0, 0, 0);

    internal static int InsertAfter(int count, int current) =>
        Apply(2, count, current, default, 0, 0, 0);

    internal static int Move(int current, int from, int to) =>
        Apply(3, 0, current, default, from, to, 0);

    internal static int Remove(int count, int current, int removed) =>
        Apply(4, count, current, default, removed, 0, 0);

    internal static PlaybackMode Cycle(PlaybackMode mode) =>
        (PlaybackMode)Apply(5, 0, 0, mode, 0, 0, 0);

    internal static int Start(int count, int index) =>
        Apply(6, count, 0, default, index, 0, 0);

    internal static int Select(int count, int index) =>
        Apply(7, count, 0, default, index, 0, 0);
}
