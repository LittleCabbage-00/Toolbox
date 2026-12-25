package com.google.zxing.activity;

import com.example.cryptoapp.L10n;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.MediaPlayer.OnCompletionListener;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;

import android.os.Vibrator;
import android.provider.Settings;


import android.text.TextUtils;


import android.view.MenuItem;
import android.view.SurfaceHolder;
import android.view.SurfaceHolder.Callback;
import android.view.SurfaceView;
import android.view.View;

import android.widget.ImageView;
import android.widget.Toast;


import androidx.annotation.NonNull;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.example.cryptoapp.Base.BaseActivity;
import com.example.cryptoapp.R;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.ChecksumException;
import com.google.zxing.DecodeHintType;
import com.google.zxing.FormatException;
import com.google.zxing.NotFoundException;
import com.google.zxing.Result;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.camera.CameraManager;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.decoding.CaptureActivityHandler;
import com.google.zxing.decoding.InactivityTimer;
import com.google.zxing.decoding.RGBLuminanceSource;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.view.ViewfinderView;

import java.io.IOException;

import java.util.Hashtable;
import java.util.List;
import java.util.Vector;




/**
 * Initial the camera
 */
public class CaptureActivity extends BaseActivity implements Callback {

    private static final int REQUEST_CODE_SCAN_GALLERY = 100;
    public static final String EXTRA_RETURN_RESULT = "return_scan_result";
    public static final String EXTRA_SCAN_RESULT = "scan_result";

    private CaptureActivityHandler handler;
    private ViewfinderView viewfinderView;
    private boolean hasSurface;
    private Vector<BarcodeFormat> decodeFormats;
    private String characterSet;
    private InactivityTimer inactivityTimer;
    private MediaPlayer mediaPlayer;
    private boolean playBeep;
    private static final float BEEP_VOLUME = 0.10f;
    private boolean vibrate;
    private boolean isOpen;
    private android.hardware.Camera.Parameters parameter;
    private Bitmap scanBitmap;
    private android.hardware.Camera camera;
    private FloatingActionButton flash;
    private boolean resultDialogShowing;
    private boolean cameraPermissionGranted;
    /** An existing Surface does not imply permission is granted; open preview only when both are ready. */
    private boolean scannerResumed;
    private boolean surfaceCallbackAttached;
    private final ActivityResultLauncher<String> cameraPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> {
                cameraPermissionGranted = granted;
                // The Surface often exists before first authorization. Post a check of isValid on the next frame
                // to avoid missing a previously delivered surfaceCreated event and leaving a black preview.
                if (granted && scannerResumed && !isFinishing()) {
                    findViewById(R.id.scanner_view).post(this::startCameraPreview);
                }
                else if (!granted) showCameraPermissionHelp();
            });

    /**
     * Called when the activity is first created.
     */
    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_scanner);

        Toolbar toolbar=(Toolbar) findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        ActionBar actionBar=getSupportActionBar();
        if (actionBar!=null){
            actionBar.setDisplayHomeAsUpEnabled(true);
        }

        CameraManager.init(getApplication());
        viewfinderView = (ViewfinderView) findViewById(R.id.viewfinder_content);
        cameraPermissionGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
        if (!cameraPermissionGranted) requestCameraPermission();

        // Flashlight button.
        flash=(FloatingActionButton)findViewById(R.id.flash);
        flash.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lightOn();
            }
        });
        findViewById(R.id.gallery).setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, REQUEST_CODE_SCAN_GALLERY);
        });
        hasSurface = false;
        inactivityTimer = new InactivityTimer(this);
    }


    /**
     * Flashlight control.
     */
    private void lightOn(){
        if (!cameraPermissionGranted) {
            requestCameraPermission();
            return;
        }
        camera = CameraManager.getCamera();
        if (camera == null) {
            Toast.makeText(this, L10n.text(R.string.l10n_camera_is_not_ready), Toast.LENGTH_SHORT).show();
            return;
        }
        parameter = camera.getParameters();
        if (!isOpen) {
            parameter.setFlashMode(android.hardware.Camera.Parameters.FLASH_MODE_TORCH);
            camera.setParameters(parameter);
            isOpen = true;
        } else {  // Turn off flashlight.
            parameter.setFlashMode(android.hardware.Camera.Parameters.FLASH_MODE_OFF);
            camera.setParameters(parameter);
            isOpen = false;
        }
    }

    /**
     * Scan a QR code image.
     * Compress before scanning.
     */
    public Result scanningImage(String path) {
        if(TextUtils.isEmpty(path)){
            return null;
        }

        Hashtable<DecodeHintType, String> hints = new Hashtable<>();
        hints.put(DecodeHintType.CHARACTER_SET, "UTF8"); //Set QR content encoding

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true; // Read original dimensions first.
        scanBitmap = BitmapFactory.decodeFile(path, options);
        options.inJustDecodeBounds = false; // Get the new dimensions.
        int sampleSize = (int) (options.outHeight / (float) 200);
        if (sampleSize <= 0)
            sampleSize = 1;
        options.inSampleSize = sampleSize;
        scanBitmap = BitmapFactory.decodeFile(path, options);
        RGBLuminanceSource source = new RGBLuminanceSource(scanBitmap);
        BinaryBitmap bitmap1 = new BinaryBitmap(new HybridBinarizer(source));
        QRCodeReader reader = new QRCodeReader();
        try {
            return reader.decode(bitmap1, hints);
        } catch (NotFoundException | ChecksumException | FormatException e) {
            e.printStackTrace();
        }
        return null;
    }

    private void requestCameraPermission() {
        if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            new MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_camera_permission_required))
                    .setMessage(L10n.text(R.string.l10n_camera_permission_is_only_used_for_live_qr_and_barco))
                    .setNegativeButton(L10n.text(R.string.l10n_use_gallery), null)
                    .setPositiveButton(L10n.text(R.string.scanner_continue), (dialog, which) ->
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA))
                    .show();
        } else cameraPermissionLauncher.launch(Manifest.permission.CAMERA);
    }

    private void showCameraPermissionHelp() {
        new MaterialAlertDialogBuilder(this).setTitle(L10n.text(R.string.l10n_camera_permission_is_disabled))
                .setMessage(L10n.text(R.string.l10n_you_can_still_scan_images_from_the_gallery_enable_ca))
                .setNegativeButton(L10n.text(R.string.l10n_continue_using_gallery), null)
                .setPositiveButton(L10n.text(R.string.l10n_open_settings), (dialog, which) -> startActivity(
                        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", getPackageName(), null))))
                .show();
    }

    private Result scanningImage(Uri uri) {
        try {
            Bitmap bitmap = BitmapFactory.decodeStream(getContentResolver().openInputStream(uri));
            if (bitmap == null) return null;
            int maxSide = Math.max(bitmap.getWidth(), bitmap.getHeight());
            if (maxSide > 1800) {
                float scale = 1800f / maxSide;
                bitmap = Bitmap.createScaledBitmap(bitmap,
                        Math.round(bitmap.getWidth() * scale),
                        Math.round(bitmap.getHeight() * scale), true);
            }
            RGBLuminanceSource source = new RGBLuminanceSource(bitmap);
            BinaryBitmap binaryBitmap = new BinaryBitmap(new HybridBinarizer(source));
            Hashtable<DecodeHintType, Object> hints = new Hashtable<>();
            hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
            return new MultiFormatReader().decode(binaryBitmap, hints);
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_SCAN_GALLERY && resultCode == Activity.RESULT_OK
                && data != null && data.getData() != null) {
            Result result = scanningImage(data.getData());
            if (result == null) {
                Toast.makeText(this, L10n.text(R.string.l10n_no_barcode_or_qr_code_detected), Toast.LENGTH_SHORT).show();
                restartScanning();
            } else {
                handleDecode(result, null);
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        setTitle(L10n.text(R.string.l10n_qr_code_scanner));
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Recheck permission after returning from system settings so a prior denial cannot permanently prevent preview.
        cameraPermissionGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
        decodeFormats = null;
        characterSet = null;
        playBeep = true;
        AudioManager audioService = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (audioService.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) {
            playBeep = false;
        }
        initBeepSound();
        vibrate = true;
        scannerResumed = true;
        if (cameraPermissionGranted) startCameraPreview();
    }

    /** Open camera only when permission, Activity and Surface are ready. Gallery scanning needs no storage permission. */
    private void startCameraPreview() {
        if (!cameraPermissionGranted || !scannerResumed || isFinishing()) return;
        SurfaceView surfaceView = (SurfaceView) findViewById(R.id.scanner_view);
        SurfaceHolder surfaceHolder = surfaceView.getHolder();

        // If authorization arrives after initial Surface creation, hasSurface may still be false.
        // Check Surface validity directly so preview starts immediately after first authorization.
        if (hasSurface || surfaceHolder.getSurface().isValid()) {
            hasSurface = true;
            initCamera(surfaceHolder);
        } else if (!surfaceCallbackAttached) {
            surfaceHolder.addCallback(this);
            surfaceHolder.setType(SurfaceHolder.SURFACE_TYPE_PUSH_BUFFERS);
            surfaceCallbackAttached = true;
        }
    }

    @Override
    protected void onPause() {
        scannerResumed = false;
        super.onPause();
        if (handler != null) {
            handler.quitSynchronously();
            handler = null;
        }
        if (cameraPermissionGranted) CameraManager.get().closeDriver();
//        this.finish();
    }

    @Override
    protected void onDestroy() {
        inactivityTimer.shutdown();
        super.onDestroy();
    }

    /**
     * Handle live camera scanning.
     */
    public void handleDecode(Result result, Bitmap barcode) {
        if (resultDialogShowing) return;
        inactivityTimer.onActivity();
        playBeepSoundAndVibrate();
        final String value = result == null ? null : result.getText();
        if (TextUtils.isEmpty(value)) {
            Toast.makeText(this, L10n.text(R.string.l10n_recognition_failed), Toast.LENGTH_SHORT).show();
            restartScanning();
            return;
        }
        if (getIntent().getBooleanExtra(EXTRA_RETURN_RESULT, false)) {
            setResult(Activity.RESULT_OK, new Intent().putExtra(EXTRA_SCAN_RESULT, value));
            finish();
            return;
        }

        resultDialogShowing = true;
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(L10n.text(R.string.l10n_scan_result))
                .setMessage(value)
                .setNegativeButton(L10n.text(R.string.l10n_copy), (dialog, which) -> {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    clipboard.setPrimaryClip(ClipData.newPlainText(L10n.text(R.string.l10n_scan_result_567), value));
                    restartScanning();
                })
                .setPositiveButton(L10n.text(R.string.l10n_continue_scanning), (dialog, which) -> restartScanning());
        if (value.startsWith("http://") || value.startsWith("https://")) {
            builder.setNeutralButton(L10n.text(R.string.l10n_open_web_page), (dialog, which) -> {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(value)));
                restartScanning();
            });
        }
        AlertDialog dialog = builder.create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnCancelListener(ignored -> restartScanning());
        dialog.show();
    }

    private void restartScanning() {
        resultDialogShowing = false;
        if (handler != null) handler.sendEmptyMessage(R.id.restart_preview);
    }

    private void handleDecodeLegacy(Result result, Bitmap barcode) {
        inactivityTimer.onActivity();
        playBeepSoundAndVibrate();
        final String resultString = result.getText();

        if (TextUtils.isEmpty(resultString)) {
            Toast.makeText(CaptureActivity.this, "Scan failed!", Toast.LENGTH_SHORT).show();
        } else {
            // Recognize web content.
            if (result.getText().contains("http")){
                // Dialog.
                AlertDialog dialog = new AlertDialog.Builder(this)
                        .setTitle(L10n.text(R.string.l10n_scan_result_570))//Set dialog title
                        .setMessage(L10n.text(R.string.l10n_web_content_detected)+result.getText().toString()+L10n.text(R.string.l10n_open_in_browser))//Set dialog content
                        // Set dialog buttons.
                        .setNegativeButton(L10n.text(R.string.l10n_cancel), new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                dialog.dismiss();
                                finish();
                            }
                        })
                        .setPositiveButton(L10n.text(R.string.l10n_open_573), new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                finish();
                                Intent intent_to_web=new Intent(Intent.ACTION_VIEW);
                                intent_to_web.setData(Uri.parse(result.getText().toString()));
                                startActivity(intent_to_web);
                            }
                        }).show();
                dialog.setCanceledOnTouchOutside(false);//Do not dismiss when tapping outside the dialog
                dialog.show();
            }else {
                // Dialog.
                AlertDialog dialog = new AlertDialog.Builder(this)
                        .setTitle(L10n.text(R.string.l10n_scan_result_570))//Set dialog title
                        .setMessage(result.getText().toString())//Set dialog content
                        // Set dialog buttons.
                        .setPositiveButton(L10n.text(R.string.l10n_ok), new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                dialog.dismiss();
                                finish();
                            }
                        }).show();
                dialog.setCanceledOnTouchOutside(false);//Do not dismiss when tapping outside the dialog
                dialog.show();
            }
        }

    }

    private void initCamera(SurfaceHolder surfaceHolder) {
        try {
            CameraManager.get().openDriver(surfaceHolder);
        } catch (IOException | RuntimeException ioe) {
            return;
        }
        if (handler == null) {
            handler = new CaptureActivityHandler(this, decodeFormats,
                    characterSet);
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width,
                               int height) {

    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (!hasSurface) {
            hasSurface = true;
            if (cameraPermissionGranted && scannerResumed) initCamera(holder);
        }

    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        hasSurface = false;

    }

    public ViewfinderView getViewfinderView() {
        return viewfinderView;
    }

    public Handler getHandler() {
        return handler;
    }

    public void drawViewfinder() {
        viewfinderView.drawViewfinder();

    }

    private void initBeepSound() {
        if (playBeep && mediaPlayer == null) {
            // The volume on STREAM_SYSTEM is not adjustable, and users found it
            // too loud,
            // so we now play on the music stream.
            setVolumeControlStream(AudioManager.STREAM_MUSIC);
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mediaPlayer.setOnCompletionListener(beepListener);

            AssetFileDescriptor file = getResources().openRawResourceFd(
                    R.raw.beep);
            try {
                mediaPlayer.setDataSource(file.getFileDescriptor(),
                        file.getStartOffset(), file.getLength());
                file.close();
                mediaPlayer.setVolume(BEEP_VOLUME, BEEP_VOLUME);
                mediaPlayer.prepare();
            } catch (IOException e) {
                mediaPlayer = null;
            }
        }
    }

    private static final long VIBRATE_DURATION = 200L;

    private void playBeepSoundAndVibrate() {
        if (playBeep && mediaPlayer != null) {
            mediaPlayer.start();
        }
        if (vibrate) {
            Vibrator vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            vibrator.vibrate(VIBRATE_DURATION);
        }
    }

    /**
     * When the beep has finished playing, rewind to queue up another one.
     */
    private final OnCompletionListener beepListener = new OnCompletionListener() {
        public void onCompletion(MediaPlayer mediaPlayer) {
            mediaPlayer.seekTo(0);
        }
    };

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        switch (item.getItemId()){
            case android.R.id.home:
                finish();
                return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
