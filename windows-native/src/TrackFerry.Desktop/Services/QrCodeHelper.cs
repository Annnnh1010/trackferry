using Microsoft.UI.Xaml.Media.Imaging;
using QRCoder;
using Windows.Storage.Streams;

namespace TrackFerry.Desktop.Services;

/// <summary>
/// 离线生成标准高容错二维码 PNG 位图（专用于网易云扫码登录等返回登录链接的场景）。
/// </summary>
public static class QrCodeHelper
{
    public static async Task<BitmapImage?> RenderAsync(string text, int pixelsPerModule = 10)
    {
        if (string.IsNullOrWhiteSpace(text)) return null;
        try
        {
            using var gen = new QRCodeGenerator();
            using var data = gen.CreateQrCode(text, QRCodeGenerator.ECCLevel.M);
            using var png = new PngByteQRCode(data);
            var bytes = png.GetGraphic(Math.Clamp(pixelsPerModule, 4, 20));
            using var ras = new InMemoryRandomAccessStream();
            using (var writer = new DataWriter(ras.GetOutputStreamAt(0)))
            {
                writer.WriteBytes(bytes);
                await writer.StoreAsync();
                await writer.FlushAsync();
                writer.DetachStream();
            }
            ras.Seek(0);
            var bmp = new BitmapImage();
            await bmp.SetSourceAsync(ras);
            return bmp;
        }
        catch
        {
            return null;
        }
    }
}
