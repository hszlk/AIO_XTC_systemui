package com.android.systemui.media;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.projection.IMediaProjection;
import android.media.projection.IMediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Process;
import android.os.ServiceManager;
import android.util.AtomicFile;
import android.util.Log;
import android.widget.Toast;

import com.android.systemui.statusbar.phone.XTCPanelView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Screen-capture consent activity (the component the framework's
 * MediaProjectionManager.createScreenCaptureIntent() resolves to inside the
 * SystemUI package).
 *
 * Vendor 1.8.00 behaviour (com.android.systemui.media.MediaProjectionPermissionActivity):
 * it does NOT show a dialog - it immediately grants the projection through the
 * hidden IMediaProjectionManager API and returns the grant to the caller:
 *
 * <pre>
 *   setResult(RESULT_OK,
 *       MediaProjectionManagerEx.getInstance(this)
 *           .getMediaProjectionIntent(uid, callingPackage));
 *   finish();
 * </pre>
 *
 * This rebuild does the same: the grant intent carries the IMediaProjection
 * binder under "android.media.projection.extra.EXTRA_MEDIA_PROJECTION", which
 * is exactly what MediaProjectionManager.getMediaProjection() consumes.
 * (No reporting, no extra signature checks beyond the platform permission.)
 */
public class MediaProjectionPermissionActivity extends Activity {

    private static final String TAG = "MediaProjectionPermission";

    /** Extra used by the in-package RecordingService request path. */
    public static final String EXTRA_FROM_SYSTEMUI = "extra_from_systemui";
    /** Compatibility alias kept from earlier reconstruct stages. */
    public static final String EXTRA_REQUEST_INTERNAL = "extra_request_internal";
    /** Reuse this (already registered) transparent activity as the image picker. */
    public static final String EXTRA_PICK_PANEL_BG = "pick_panel_bg";
    private static final int REQ_PICK_BG = 1001;
    private static final String STATE_BUILT_IN_PICKER = "built_in_picker";
    private boolean mUsingBuiltInPicker;

    private static final String EXTRA_MEDIA_PROJECTION =
            "android.media.projection.extra.EXTRA_MEDIA_PROJECTION";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getIntent() != null
                && getIntent().getBooleanExtra(EXTRA_PICK_PANEL_BG, false)) {
            if (savedInstanceState == null) {
                pickPanelBackground();
            } else if (savedInstanceState.getBoolean(STATE_BUILT_IN_PICKER)) {
                showBuiltInPicker();
            }
            return;
        }
        int resultCode = RESULT_CANCELED;
        Intent result = null;
        try {
            String callingPackage = getCallingPackage();
            int uid;
            String pkg;
            if (callingPackage != null) {
                uid = getPackageManager().getApplicationInfo(callingPackage, 0).uid;
                pkg = callingPackage;
            } else {
                uid = Process.myUid();
                pkg = getPackageName();
            }
            result = createGrantIntent(uid, pkg);
            if (result != null) {
                resultCode = RESULT_OK;
            }
        } catch (Throwable t) {
            Log.w(TAG, "unable to grant screen capture: " + t);
        }
        setResult(resultCode, result);
        finish();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(STATE_BUILT_IN_PICKER, mUsingBuiltInPicker);
    }

    private void pickPanelBackground() {
        // Prefer the user's file manager; watches often have no DocumentsUI.
        if (!launchImagePicker(Intent.ACTION_GET_CONTENT, "bin.mt.plus")
                && !launchImagePicker(Intent.ACTION_GET_CONTENT, "bin.mt.plus.canary")
                && !launchImagePicker(Intent.ACTION_OPEN_DOCUMENT, null)
                && !launchImagePicker(Intent.ACTION_GET_CONTENT, null)) {
            showBuiltInPicker();
        }
    }

    private boolean launchImagePicker(String action, String packageName) {
        Intent intent = new Intent(action);
        intent.setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (packageName != null) intent.setPackage(packageName);
        try {
            startActivityForResult(intent, REQ_PICK_BG);
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Log.d(TAG, "picker unavailable: " + action + " " + packageName, unavailable);
            return false;
        }
    }

    /** Watches without a document picker can still select locally stored pictures. */
    private void showBuiltInPicker() {
        mUsingBuiltInPicker = true;
        final java.util.List<File> images = collectImages();
        if (images.isEmpty()) {
            Log.w(TAG, "no pictures found on the device");
            android.widget.Toast.makeText(this, "没有找到图片", android.widget.Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        android.widget.ListView list = new android.widget.ListView(this);
        list.setBackgroundColor(0xFF111111);
        android.widget.ArrayAdapter<java.io.File> adapter =
                new android.widget.ArrayAdapter<java.io.File>(this,
                        android.R.layout.simple_list_item_1, images) {
                    @Override
                    public android.view.View getView(int position, android.view.View convertView,
                            android.view.ViewGroup parent) {
                        android.view.View view = super.getView(position, convertView, parent);
                        android.widget.TextView text = (android.widget.TextView) view
                                .findViewById(android.R.id.text1);
                        if (text != null) {
                            java.io.File file = images.get(position);
                            text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f);
                            text.setTextColor(0xFFFFFFFF);
                            text.setText(file.getName() + "   "
                                    + (file.length() / 1024) + " KB");
                        }
                        return view;
                    }
                };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent,
                    android.view.View view, int position, long id) {
                File image = images.get(position);
                if (!saveBackground(() -> new FileInputStream(image))) {
                    showImageError();
                }
            }
        });
        setContentView(list);
    }

    private java.util.List<File> collectImages() {
        java.util.Set<File> images = new java.util.HashSet<>();
        File storage = android.os.Environment.getExternalStorageDirectory();
        for (String directory : new String[]{"DCIM", "Pictures", "Download", "Screenshots",
                "Photo", "image"}) {
            collectImages(new File(storage, directory), 3, images);
        }
        collectImages(storage, 0, images);
        java.util.List<File> sorted = new java.util.ArrayList<>(images);
        sorted.sort(java.util.Comparator.comparingLong(File::lastModified).reversed());
        return sorted.subList(0, Math.min(120, sorted.size()));
    }

    private void collectImages(File directory, int depth, java.util.Set<File> images) {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                if (depth > 0) collectImages(file, depth - 1, images);
                continue;
            }
            String name = file.getName().toLowerCase(java.util.Locale.ROOT);
            if (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png")
                    || name.endsWith(".webp") || name.endsWith(".bmp")) {
                images.add(file);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_BG) return;
        if (resultCode != RESULT_OK) {
            finish();
            return;
        }
        Uri uri = data == null ? null : data.getData();
        if (uri == null && data != null && data.getClipData() != null
                && data.getClipData().getItemCount() > 0) {
            uri = data.getClipData().getItemAt(0).getUri();
        }
        final Uri selected = uri;
        if (selected == null || !saveBackground(() -> getContentResolver().openInputStream(selected))) {
            showImageError();
            showBuiltInPicker();
        }
    }

    private interface ImageInput {
        InputStream open() throws IOException;
    }

    private boolean saveBackground(ImageInput input) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        Bitmap bitmap = null;
        AtomicFile target = new AtomicFile(new File(getFilesDir(), "panel_bg.png"));
        FileOutputStream output = null;
        try {
            try (InputStream stream = input.open()) {
                BitmapFactory.decodeStream(stream, null, options);
            }
            if (options.outWidth <= 0 || options.outHeight <= 0) return false;
            int sample = 1;
            while (options.outWidth / sample > 1080 || options.outHeight / sample > 1920) {
                sample *= 2;
            }
            options.inSampleSize = sample;
            options.inJustDecodeBounds = false;
            try (InputStream stream = input.open()) {
                bitmap = BitmapFactory.decodeStream(stream, null, options);
            }
            if (bitmap == null) return false;
            output = target.startWrite();
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) return false;
            target.finishWrite(output);
            output = null;
        } catch (IOException | RuntimeException failure) {
            Log.w(TAG, "unable to save panel background", failure);
            return false;
        } finally {
            if (output != null) target.failWrite(output);
            if (bitmap != null) bitmap.recycle();
        }
        finish();
        new Handler(getMainLooper()).post(XTCPanelView::expandActive);
        return true;
    }

    private void showImageError() {
        Toast.makeText(this, "无法读取或保存这张图片", Toast.LENGTH_SHORT).show();
    }

    /**
     * Creates the projection grant through the hidden IMediaProjectionManager:
     * {@code createProjection(int uid, String packageName, int type, boolean isPermanentGrant)}
     * - the Android 8.x signature the vendor helper uses.
     */
    private Intent createGrantIntent(int uid, String packageName) {
        try {
            IMediaProjectionManager manager = IMediaProjectionManager.Stub.asInterface(
                    ServiceManager.getService("media_projection"));
            if (manager == null) {
                Log.w(TAG, "media_projection service unavailable");
                return null;
            }
            IMediaProjection projection = manager.createProjection(
                    uid,
                    packageName,
                    0,
                    false);
            if (projection == null) {
                Log.w(TAG, "createProjection returned null");
                return null;
            }
            Intent intent = new Intent();
            Bundle bundle = new Bundle();
            bundle.putBinder(EXTRA_MEDIA_PROJECTION, projection.asBinder());
            intent.putExtras(bundle);
            return intent;
        } catch (Throwable t) {
            Log.e(TAG, "vendor createProjection failed", t);
            return null;
        }
    }
}
