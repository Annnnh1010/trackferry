namespace TrackFerry.Desktop.Controls;

/// <summary>
/// 给播放页动画限帧。系统按显示器刷新率回调，144、240 Hz 的屏幕会把频谱和封面效果多画好几倍；
/// 这里攒够 <see cref="MinStep"/> 才放行一次，每次放行都落在整数个刷新周期上，节奏均匀。
/// 60、75、90 Hz 照常每帧画；120、144 Hz 隔帧画，240 Hz 每三帧画一次。
/// </summary>
internal struct FramePacer
{
    /// <summary>比 90 Hz 的一帧（11.1 毫秒）略短，回调早到一点也不会漏掉一帧。</summary>
    public const double MinStep = 0.0105;
    /// <summary>只剩缓慢流动的水波时用，约每秒 30 帧。</summary>
    public const double CalmStep = 0.028;
    /// <summary>卡顿或刚恢复时最多按这么久推进，动画不会猛跳。</summary>
    public const double MaxStep = 0.05;

    private double _pending;

    /// <summary>这一帧该不该画；该画时 step 是距上次画过去的秒数。</summary>
    public bool Step(double elapsed, out double step, double minStep = MinStep)
    {
        if (elapsed > 0) _pending += elapsed;
        if (_pending < minStep)
        {
            step = 0;
            return false;
        }
        step = Math.Min(_pending, MaxStep);
        _pending = 0;
        return true;
    }

    public void Reset() => _pending = 0;
}
