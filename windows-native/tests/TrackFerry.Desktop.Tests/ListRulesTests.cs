using TrackFerry.CoreBridge.State;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public sealed class ListRulesTests
{
    [Fact]
    public void Upcoming_FollowsSharedCases()
    {
        foreach (var c in ListRules.Cases)
            Assert.Equal(c.Want, ListRules.Upcoming(c.Count, c.Pos, c.Mode));
    }
}
