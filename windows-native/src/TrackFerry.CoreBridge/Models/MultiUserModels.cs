using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.Models;

/// <summary>
/// 当前登录用户身份（来自 GET /api/client/v1/me 或 /api/session）。
/// </summary>
public sealed record ClientUserInfo(
    long Id,
    string Username,
    string Name,
    string Role
)
{
    public bool IsAdmin => string.Equals(Role, "admin", StringComparison.OrdinalIgnoreCase);
}

/// <summary>
/// 当前用户权限能力摘要。
/// </summary>
public sealed record ClientCanInfo(
    bool Settings,
    bool AllAlarmDevices,
    IReadOnlyList<string> AlarmDevices,
    string ManageLists
)
{
    public bool CanManageAnyAlarm => ClientPolicy.AlarmAccess(AllAlarmDevices, AlarmDevices, null);
    public bool CanManageSpeakerAlarm(string deviceId) =>
        ClientPolicy.AlarmAccess(AllAlarmDevices, AlarmDevices, deviceId);
}

/// <summary>
/// GET /api/client/v1/me 完整响应。
/// </summary>
public sealed record ClientMeInfo(ClientUserInfo User, ClientCanInfo Can, string ExperienceMode = "legacy",
    bool CanChangeMode = false, string ServerId = "",
    string NetworkHomeUrl = "", string NetworkAwayUrl = "", bool NetworkCanTranscode = true,
    IReadOnlyList<string>? NetworkAwayRemoved = null)
{
    public bool IsLocalPlayer => ExperienceMode == "local_player";
    public bool CanUseHomeControl => ExperienceMode is "home_control" or "legacy";
    public static ClientMeInfo Unconfirmed { get; } = new(
        new ClientUserInfo(0, "", "身份待确认", "unknown"),
        new ClientCanInfo(false, false, Array.Empty<string>(), "none"), "unconfirmed");
    public static ClientMeInfo DefaultAdmin { get; } = new(
        new ClientUserInfo(1, "admin", "管理员", "admin"),
        new ClientCanInfo(true, true, Array.Empty<string>(), "all"));
}

/// <summary>
/// 家庭成员列表项（管理员视角，来自 GET /api/users）。
/// </summary>
public sealed record UserAccountSummary(
    long Id,
    string Username,
    string DisplayName,
    string Role,
    bool Disabled,
    int DeviceCount,
    IReadOnlyList<string> ListIds,
    IReadOnlyList<string> AlarmDevices
);

/// <summary>
/// 用户登录设备项（网页会话或原生客户端设备）。
/// </summary>
public sealed record UserDeviceEntry(
    string Kind,
    string Id,
    string Name,
    string Platform,
    string LastSeenAt,
    string CreatedAt,
    bool Current
);
