using System;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.ApplicationModel.DataTransfer;
using Windows.Devices.Enumeration;
using Windows.Graphics.Imaging;
using Windows.Media.Capture;
using Windows.Media.Capture.Frames;
using Windows.Media.MediaProperties;
using Windows.Storage;
using Windows.Storage.Pickers;
using Windows.Storage.Streams;
using WinRT.Interop;
using ZXing;

namespace LanWebClient.WinUI;

public sealed partial class QrScanDialog : ContentDialog
{
    private static readonly BarcodeReaderGeneric Reader = new()
    {
        AutoRotate = true,
        Options = new ZXing.Common.DecodingOptions
        {
            TryHarder = true,
            PossibleFormats = new[] { BarcodeFormat.QR_CODE }
        }
    };

    private MediaCapture? _capture;
    private MediaFrameReader? _reader;
    private bool _cameraRunning;
    private int _decoding;
    private bool _stopping;

    public string QrText { get; private set; } = "";

    public QrScanDialog()
    {
        InitializeComponent();
        Closed += async (_, _) => await StopCameraAsync();
    }

    private void PrimaryButton_Click(ContentDialog sender, ContentDialogButtonClickEventArgs args)
    {
        var text = PasteBox.Text.Trim();
        if (string.IsNullOrEmpty(text))
        {
            args.Cancel = true;
            StatusText.Text = "先扫码、选图片，或粘贴二维码里的链接。";
            return;
        }
        QrText = text;
    }

    private void SetBusy(bool busy, string text = "")
    {
        BusyRing.IsActive = busy;
        BusyRing.Visibility = busy ? Visibility.Visible : Visibility.Collapsed;
        if (!string.IsNullOrEmpty(text)) StatusText.Text = text;
    }

    private async void PickImage_Click(object sender, RoutedEventArgs e)
    {
        if (_cameraRunning) return;
        var picker = new FileOpenPicker();
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(App.MainWindow!));
        picker.FileTypeFilter.Add(".png");
        picker.FileTypeFilter.Add(".jpg");
        picker.FileTypeFilter.Add(".jpeg");
        picker.FileTypeFilter.Add(".bmp");
        picker.FileTypeFilter.Add(".gif");
        var file = await picker.PickSingleFileAsync();
        if (file is null) return;
        SetBusy(true, "正在识别图片…");
        try
        {
            var text = await DecodeFileAsync(file);
            if (string.IsNullOrEmpty(text))
            {
                SetBusy(false, "没有在图片里识别到二维码。");
                return;
            }
            QrText = text;
            PasteBox.Text = text;
            Hide();
        }
        catch (Exception ex)
        {
            SetBusy(false, "识别失败：" + ex.Message);
        }
    }

    private async void Clipboard_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            var content = Clipboard.GetContent();
            if (!content.Contains(StandardDataFormats.Text)) return;
            var text = await content.GetTextAsync();
            if (!string.IsNullOrWhiteSpace(text))
            {
                PasteBox.Text = text.Trim();
                SetBusy(false, "已读取剪贴板，点「使用此地址」继续。");
            }
        }
        catch (Exception ex)
        {
            StatusText.Text = "读剪贴板失败：" + ex.Message;
        }
    }

    private async void Camera_Click(object sender, RoutedEventArgs e)
    {
        if (_cameraRunning)
        {
            await StopCameraAsync();
            return;
        }
        await StartCameraAsync();
    }

    private async Task StartCameraAsync()
    {
        SetBusy(true, "正在打开摄像头…");
        try
        {
            var devices = await DeviceInformation.FindAllAsync(DeviceClass.VideoCapture);
            var device = devices.FirstOrDefault(x => x.IsEnabled);
            if (device is null)
            {
                SetBusy(false, "没有找到可用摄像头，可以从图片或剪贴板导入。");
                return;
            }
            _capture = new MediaCapture();
            await _capture.InitializeAsync(new MediaCaptureInitializationSettings
            {
                VideoDeviceId = device.Id,
                StreamingCaptureMode = StreamingCaptureMode.Video,
                MemoryPreference = MediaCaptureMemoryPreference.Cpu
            });
            var source = _capture.FrameSources.Values
                .FirstOrDefault(x => x.Info.SourceKind == MediaFrameSourceKind.Color);
            if (source is null)
            {
                await StopCameraAsync();
                SetBusy(false, "摄像头没有可用的彩色画面。");
                return;
            }
            _reader = await _capture.CreateFrameReaderAsync(source, MediaEncodingSubtypes.Bgra8);
            _reader.FrameArrived += Reader_FrameArrived;
            await _reader.StartAsync();
            _cameraRunning = true;
            CameraButton.Content = "停止摄像头";
            SetBusy(true, "摄像头已打开，把二维码放进取景范围…");
        }
        catch (Exception ex)
        {
            await StopCameraAsync();
            SetBusy(false, "摄像头启动失败：" + ex.Message + "；可以用图片或剪贴板。");
        }
    }

    private async Task StopCameraAsync()
    {
        if (_stopping) return;
        _stopping = true;
        _cameraRunning = false;
        try
        {
            if (_reader is not null)
            {
                _reader.FrameArrived -= Reader_FrameArrived;
                try { await _reader.StopAsync(); } catch { }
                _reader.Dispose();
                _reader = null;
            }
            _capture?.Dispose();
            _capture = null;
        }
        catch { }
        _stopping = false;
        CameraButton.Content = "摄像头扫码";
        SetBusy(false, "摄像头已停止。");
    }

    private void Reader_FrameArrived(MediaFrameReader sender, MediaFrameArrivedEventArgs args)
    {
        if (!_cameraRunning || _stopping || Interlocked.Exchange(ref _decoding, 1) != 0) return;
        try
        {
            using var frame = sender.TryAcquireLatestFrame();
            if (frame is null) return;
            using var bitmap = frame.VideoMediaFrame?.SoftwareBitmap;
            if (bitmap is null) return;
            var text = DecodeSoftwareBitmap(bitmap);
            if (string.IsNullOrEmpty(text)) return;
            _cameraRunning = false;
            _ = DispatcherQueue.TryEnqueue(async () =>
            {
                QrText = text;
                PasteBox.Text = text;
                await StopCameraAsync();
                Hide();
            });
        }
        catch { }
        finally
        {
            Interlocked.Exchange(ref _decoding, 0);
        }
    }

    private static async Task<string?> DecodeFileAsync(StorageFile file)
    {
        using var stream = await file.OpenReadAsync();
        var decoder = await BitmapDecoder.CreateAsync(stream);
        using var bitmap = await decoder.GetSoftwareBitmapAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied);
        return DecodeSoftwareBitmap(bitmap);
    }

    private static string? DecodeSoftwareBitmap(SoftwareBitmap bitmap)
    {
        var length = bitmap.PixelWidth * bitmap.PixelHeight * 4;
        var buffer = new Windows.Storage.Streams.Buffer((uint)length);
        bitmap.CopyToBuffer(buffer);
        using var reader = DataReader.FromBuffer(buffer);
        var bytes = new byte[length];
        reader.ReadBytes(bytes);
        try
        {
            var source = new RGBLuminanceSource(bytes, bitmap.PixelWidth, bitmap.PixelHeight,
                RGBLuminanceSource.BitmapFormat.BGRA32);
            return Reader.Decode(source)?.Text;
        }
        catch
        {
            return null;
        }
    }
}
