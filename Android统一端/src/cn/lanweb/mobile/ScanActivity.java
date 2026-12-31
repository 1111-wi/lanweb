package cn.lanweb.mobile;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 相机扫码页：识别电脑端二维码，也支持从相册选图 */
public class ScanActivity extends BaseActivity implements SurfaceHolder.Callback {
    private static final int REQ_CAM = 7;
    private static final int REQ_PICK = 8;

    private SurfaceView surface;
    private FrameLayout rootView;
    private Camera camera;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private MultiFormatReader reader;
    private Map<DecodeHintType, Object> hints;

    private volatile boolean decoding = false;
    private volatile boolean finished = false;
    private int previewW = 0;
    private int previewH = 0;
    private int orientationDegrees = 90;
    private int frameCount = 0;
    private boolean torchOn = false;
    private boolean hasFlash = false;

    private Button torchBtn;
    private TextView hintText;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        reader = new MultiFormatReader();
        hints = new EnumMap<>(DecodeHintType.class);
        List<BarcodeFormat> formats = new ArrayList<>();
        formats.add(BarcodeFormat.QR_CODE);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, formats);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");

        buildUi();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM);
        }
    }


    @Override
    protected boolean forceDarkChrome() {
        return true;
    }

    private void buildUi() {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        FrameLayout root = new FrameLayout(this);
        rootView = root;
        root.setBackgroundColor(0xFF05070C);

        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        root.addView(surface, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout overlay = Ui.column(this);
        overlay.setClickable(false);
        FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        root.addView(overlay, olp);

        // 顶部栏（横屏高度有限，收紧上下留白）
        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 16), Ui.dp(this, landscape ? 8 : 20), Ui.dp(this, 16), Ui.dp(this, landscape ? 4 : 8));
        TextView close = Ui.text(this, "✕", 20, 0xFFE8ECF5, false);
        close.setGravity(Gravity.CENTER);
        close.setOnClickListener(v -> finish());
        top.addView(close, Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
        TextView title = Ui.text(this, "扫描二维码", 16, 0xFFE8ECF5, true);
        LinearLayout.LayoutParams tp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tp.leftMargin = Ui.dp(this, 8);
        top.addView(title, tp);
        overlay.addView(top);

        View spacer1 = new View(this);
        overlay.addView(spacer1, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        GuideView guide = new GuideView(this);
        int guideSize = Ui.dp(this, 250);
        if (landscape) {
            int screenH = getResources().getDisplayMetrics().heightPixels;
            guideSize = Math.max(Ui.dp(this, 112), Math.min(guideSize, Math.round(screenH * 0.44f)));
        }
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(guideSize, guideSize);
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        overlay.addView(guide, glp);

        hintText = Ui.text(this, "把服务端的二维码放进框里", 13, 0xFFB9C2D6, false);
        hintText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = Ui.dp(this, landscape ? 8 : 22);
        overlay.addView(hintText, hp);

        View spacer2 = new View(this);
        overlay.addView(spacer2, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // 底部操作
        LinearLayout bottom = Ui.row(this);
        bottom.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20), Ui.dp(this, landscape ? 10 : 30));
        bottom.setGravity(Gravity.CENTER);

        Button album = new Button(this);
        album.setText("从相册选二维码");
        album.setAllCaps(false);
        album.setTextSize(14);
        album.setTextColor(0xFFE8ECF5);
        album.setBackground(Ui.ripple(this, Ui.roundStroke(this, 0xCC1B2130, 14, 0xFF3A4357, 1)));
        album.setOnClickListener(v -> pickImage());
        LinearLayout.LayoutParams abp = Ui.lp(Ui.dp(this, 150), Ui.dp(this, 46));
        abp.rightMargin = Ui.dp(this, 10);
        bottom.addView(album, abp);

        torchBtn = new Button(this);
        torchBtn.setText("手电筒");
        torchBtn.setAllCaps(false);
        torchBtn.setTextSize(14);
        torchBtn.setTextColor(0xFFE8ECF5);
        torchBtn.setBackground(Ui.ripple(this, Ui.roundStroke(this, 0xCC1B2130, 14, 0xFF3A4357, 1)));
        torchBtn.setOnClickListener(v -> toggleTorch());
        bottom.addView(torchBtn, Ui.lp(Ui.dp(this, 110), Ui.dp(this, 46)));

        overlay.addView(bottom);

        setContentView(root);
    }

    private void pickImage() {
        Intent i = new Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
        i.setType("image/*");
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            toast("打不开相册");
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_CAM) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
                if (surface != null && surface.getHolder().getSurface() != null) {
                    openCamera(surface.getHolder());
                }
            } else {
                toast("没有相机权限，可以从相册选二维码");
            }
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openCamera(holder);
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        fitPreview();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        releaseCamera();
    }

    private void openCamera(SurfaceHolder holder) {
        if (camera != null) {
            return;
        }
        try {
            camera = Camera.open();
        } catch (Exception e) {
            toast("相机被占用，可以先关掉其他相机应用");
            return;
        }
        try {
            Camera.Parameters mp = camera.getParameters();
            orientationDegrees = calcDisplayOrientation();
            List<Camera.Size> sizes = mp.getSupportedPreviewSizes();
            Camera.Size best = null;
            float bestDiff = Float.MAX_VALUE;
            long bestArea = 0;
            float targetAspect = screenAspect();
            if (sizes != null) {
                for (Camera.Size s : sizes) {
                    if (s.width <= 1280 && s.height <= 960) {
                        // 预览帧是横向的，旋转 90° 后屏幕上的宽高比是 height / width
                        int longSide = Math.max(s.width, s.height);
                        int shortSide = Math.min(s.width, s.height);
                        float previewAspect = shortSide / (float) longSide;
                        float diff = Math.abs(previewAspect - targetAspect);
                        long area = (long) s.width * s.height;
                        // 先选比例最接近屏幕的，比例相同再选分辨率更高的
                        if (best == null || diff < bestDiff - 0.002f
                                || (Math.abs(diff - bestDiff) <= 0.002f && area > bestArea)) {
                            best = s;
                            bestDiff = diff;
                            bestArea = area;
                        }
                    }
                }
                if (best == null && !sizes.isEmpty()) {
                    best = sizes.get(0);
                }
            }
            if (best != null) {
                previewW = best.width;
                previewH = best.height;
                mp.setPreviewSize(previewW, previewH);
            }
            List<String> focus = mp.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                mp.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            hasFlash = getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH);
            camera.setParameters(mp);
            camera.setDisplayOrientation(orientationDegrees);
            camera.setPreviewDisplay(holder);
            fitPreview();
            camera.setPreviewCallback(new Camera.PreviewCallback() {
                @Override
                public void onPreviewFrame(byte[] data, Camera cam) {
                    if (decoding || finished || data == null || previewW == 0) {
                        return;
                    }
                    frameCount++;
                    if (frameCount % 3 != 0) {
                        return;
                    }
                    decoding = true;
                    final byte[] frame = data.clone();
                    final int w = previewW;
                    final int h = previewH;
                    worker.execute(() -> {
                        try {
                            String text = tryDecode(frame, w, h);
                            if (text != null && !finished) {
                                finished = true;
                                main.post(() -> done(text));
                            }
                        } finally {
                            decoding = false;
                        }
                    });
                }
            });
            camera.startPreview();
        } catch (Exception e) {
            toast("相机启动失败：" + ConnectActivity.msgOf(e));
            releaseCamera();
        }
    }

    /**
     * 按当前屏幕方向计算相机预览的显示旋转角：
     * 竖屏 90°、横屏 0°，反向横屏 180°（前置摄像头另按镜像公式）。
     * 相机预览帧始终是横向的，不随屏幕旋转，所以必须跟着屏幕方向重算。
     */
    private int calcDisplayOrientation() {
        Camera.CameraInfo info = new Camera.CameraInfo();
        int count = Camera.getNumberOfCameras();
        if (count <= 0) {
            return 90;
        }
        boolean got = false;
        for (int i = 0; i < count; i++) {
            Camera.getCameraInfo(i, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) {
                got = true;
                break;
            }
        }
        if (!got) {
            Camera.getCameraInfo(0, info);
        }
        int degrees = 0;
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        switch (rotation) {
            case Surface.ROTATION_90:
                degrees = 90;
                break;
            case Surface.ROTATION_180:
                degrees = 180;
                break;
            case Surface.ROTATION_270:
                degrees = 270;
                break;
            default:
                degrees = 0;
                break;
        }
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            return (360 - ((info.orientation + degrees) % 360)) % 360;
        }
        return (info.orientation - degrees + 360) % 360;
    }

    /** 当前屏幕的宽高比（短边/长边），扫码页竖屏、横屏都适用 */
    private float screenAspect() {
        int w = 0;
        int h = 0;
        if (rootView != null) {
            w = rootView.getWidth();
            h = rootView.getHeight();
        }
        if (w <= 0 || h <= 0) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            w = dm.widthPixels;
            h = dm.heightPixels;
        }
        if (w <= 0 || h <= 0) {
            return 9f / 16f;
        }
        return Math.min(w, h) / (float) Math.max(w, h);
    }

    /**
     * 相机预览帧是横向的：竖屏时 displayOrientation 为 90/270，画面上短边作宽；
     * 横屏时 displayOrientation 为 0/180，画面按长边作宽。SurfaceView 按对应的
     * 显示宽高比居中，不能直接拉满屏幕，否则预览会被压扁或拉长。
     */
    private void fitPreview() {
        if (surface == null || rootView == null || previewW <= 0 || previewH <= 0) {
            return;
        }
        int rootW = rootView.getWidth();
        int rootH = rootView.getHeight();
        if (rootW <= 0 || rootH <= 0) {
            rootView.post(this::fitPreview);
            return;
        }
        int longSide = Math.max(previewW, previewH);
        int shortSide = Math.min(previewW, previewH);
        boolean upright = orientationDegrees == 90 || orientationDegrees == 270;
        float displayAspect = upright ? shortSide / (float) longSide : longSide / (float) shortSide;
        if (displayAspect <= 0f) {
            return;
        }
        int w = rootW;
        int h = Math.round(w / displayAspect);
        if (h > rootH) {
            h = rootH;
            w = Math.round(h * displayAspect);
        }
        w = Math.max(1, Math.min(w, rootW));
        h = Math.max(1, Math.min(h, rootH));

        ViewGroup.LayoutParams old = surface.getLayoutParams();
        if (old instanceof FrameLayout.LayoutParams
                && old.width == w && old.height == h) {
            return;
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = Gravity.CENTER;
        surface.setLayoutParams(lp);
    }

    private void releaseCamera() {
        if (camera != null) {
            try {
                camera.setPreviewCallback(null);
                camera.stopPreview();
            } catch (Exception ignored) {
            }
            try {
                camera.release();
            } catch (Exception ignored) {
            }
            camera = null;
        }
    }

    private String tryDecode(byte[] data, int w, int h) {
        String r = decodeYuv(data, w, h);
        if (r != null) {
            return r;
        }
        byte[] rotated = rotate90(data, w, h);
        return decodeYuv(rotated, h, w);
    }

    private String decodeYuv(byte[] data, int w, int h) {
        try {
            PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false);
            BinaryBitmap bmp = new BinaryBitmap(new HybridBinarizer(src));
            Result res = reader.decode(bmp, hints);
            return res == null ? null : res.getText();
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] rotate90(byte[] src, int w, int h) {
        byte[] out = new byte[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                out[x * h + (h - 1 - y)] = src[row + x];
            }
        }
        return out;
    }

    private void toggleTorch() {
        if (camera == null) {
            return;
        }
        if (!hasFlash) {
            toast("这台手机没有闪光灯");
            return;
        }
        try {
            Camera.Parameters mp = camera.getParameters();
            torchOn = !torchOn;
            mp.setFlashMode(torchOn ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
            camera.setParameters(mp);
            torchBtn.setText(torchOn ? "关闭手电" : "手电筒");
        } catch (Exception e) {
            toast("手电筒不可用");
        }
    }

    private void done(String text) {
        Intent data = new Intent();
        data.putExtra("text", text);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    protected void onPause() {
        releaseCamera();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK && res == RESULT_OK && data != null && data.getData() != null) {
            decodeFromUri(data.getData());
        }
    }

    private void decodeFromUri(final Uri uri) {
        main.post(() -> hintText.setText("正在识别图片…"));
        worker.execute(() -> {
            String text = null;
            try {
                InputStream in = getContentResolver().openInputStream(uri);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeStream(in, null, o);
                if (in != null) {
                    in.close();
                }
                int sample = 1;
                int max = Math.max(o.outWidth, o.outHeight);
                while (max / sample > 1200) {
                    sample *= 2;
                }
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                InputStream in2 = getContentResolver().openInputStream(uri);
                Bitmap bmp = BitmapFactory.decodeStream(in2, null, o2);
                if (in2 != null) {
                    in2.close();
                }
                if (bmp != null) {
                    int w = bmp.getWidth();
                    int h = bmp.getHeight();
                    int[] px = new int[w * h];
                    bmp.getPixels(px, 0, w, 0, 0, w, h);
                    bmp.recycle();
                    text = decodePixels(px, w, h);
                }
            } catch (Exception ignored) {
            }
            final String result = text;
            main.post(() -> {
                if (result != null) {
                    done(result);
                } else {
                    hintText.setText("这张图里没找到二维码");
                    toast("没识别到二维码，换一张试试");
                }
            });
        });
    }

    private String decodePixels(int[] px, int w, int h) {
        try {
            RGBLuminanceSource src = new RGBLuminanceSource(w, h, px);
            BinaryBitmap bmp = new BinaryBitmap(new HybridBinarizer(src));
            Result res = reader.decode(bmp, hints);
            return res == null ? null : res.getText();
        } catch (Exception e) {
            return null;
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    /** 取景框的四个角 */
    static class GuideView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        GuideView(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            int pad = Ui.dp(getContext(), 2);
            int len = Ui.dp(getContext(), 30);
            int sw = Ui.dp(getContext(), 3);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x14FFFFFF);
            canvas.drawRoundRect(pad, pad, w - pad, h - pad, Ui.dp(getContext(), 18), Ui.dp(getContext(), 18), paint);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(sw);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(0xFF4880FF);
            float r = Ui.dp(getContext(), 18);
            // 左上
            canvas.drawLine(pad + r, pad, pad + len, pad, paint);
            canvas.drawLine(pad, pad + r, pad, pad + len, paint);
            // 右上
            canvas.drawLine(w - pad - len, pad, w - pad - r, pad, paint);
            canvas.drawLine(w - pad, pad + r, w - pad, pad + len, paint);
            // 左下
            canvas.drawLine(pad + r, h - pad, pad + len, h - pad, paint);
            canvas.drawLine(pad, h - pad - len, pad, h - pad - r, paint);
            // 右下
            canvas.drawLine(w - pad - len, h - pad, w - pad - r, h - pad, paint);
            canvas.drawLine(w - pad, h - pad - len, w - pad, h - pad - r, paint);
        }
    }
}

