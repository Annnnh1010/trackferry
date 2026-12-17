namespace TrackFerry.Desktop.Controls;

internal sealed class IconMotion
{
    private double _velocity;
    public double Position { get; private set; }
    public double Target { get; private set; }
    public bool Moving => Position != Target || _velocity != 0;

    public void Set(bool active, bool animate)
    {
        Target = active ? 1 : 0;
        if (animate) return;
        Position = Target;
        _velocity = 0;
    }

    public void Advance(double elapsedSeconds)
    {
        if (!Moving) return;
        const double decay = IconPaths.Damping / 2;
        var frequency = Math.Sqrt(IconPaths.Stiffness - decay * decay);
        var offset = Position - Target;
        var sine = Math.Sin(frequency * elapsedSeconds) / frequency;
        var cosine = Math.Cos(frequency * elapsedSeconds);
        var envelope = Math.Exp(-decay * elapsedSeconds);
        Position = Target + envelope * (offset * cosine + (_velocity + decay * offset) * sine);
        _velocity = envelope * (_velocity * cosine - (decay * _velocity + IconPaths.Stiffness * offset) * sine);
        if (Math.Abs(Position - Target) < 0.001 && Math.Abs(_velocity) < 0.02)
            Set(Target == 1, false);
    }

    public static (int Start, double Fraction) Segment(int keyCount, double progress)
    {
        var time = Math.Clamp(progress, 0, 1) * (keyCount - 1);
        var start = Math.Min((int)time, keyCount - 2);
        return (start, time - start);
    }
}
