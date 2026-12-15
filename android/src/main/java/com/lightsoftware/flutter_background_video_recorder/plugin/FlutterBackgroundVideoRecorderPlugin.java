package com.lightsoftware.flutter_background_video_recorder.plugin;

import static android.content.Context.BIND_AUTO_CREATE;

import static androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale;

import io.flutter.embedding.engine.plugins.activity.ActivityAware;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.plugin.common.EventChannel;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;
import io.flutter.plugin.common.MethodChannel.MethodCallHandler;
import io.flutter.plugin.common.MethodChannel.Result;
import io.flutter.plugin.common.PluginRegistry;

import services.VideoRecorderService;

/** FlutterBackgroundVideoRecorderPlugin */
public class FlutterBackgroundVideoRecorderPlugin extends BroadcastReceiver implements FlutterPlugin, MethodCallHandler, ActivityAware, PluginRegistry.RequestPermissionsResultListener, EventChannel.StreamHandler {
  private static final String TAG = "LightBackgroundVideoRecorder/Plugin";
  private static final int REQUEST_CAMERA_AUDIO_PERMISSION_RESULT = 4415;
  private static final int REQUEST_READ_WRITE_PERMISSION_RESULT = 4416;

  public static final String RECORDING_RECEIVER = "RECORDING_RECEIVER";
  private static final int STATUS_RECORDING = 1;
  private static final int STATUS_STOPPED = 2;
  private static final int STATUS_INITIALIZING = 3;
  private static final int STATUS_EXCEPTION = -1;

  /// The MethodChannel and EventChannel that will the communication between Flutter and native Android
  ///
  /// This local reference serves to register the plugin with the Flutter Engine and unregister it
  /// when the Flutter Engine is detached from the Activity
  private MethodChannel channel;
  private EventChannel eventChannel;
  private EventChannel.EventSink mEventSink;
  private VideoRecorderService mVideoRecordingService;

  private Context mContext;
  private Activity mActivity;
  private MethodCall configurationCall;
  private final Map<String, Boolean> permissions = new HashMap<>();

  private int mRecordingStatus = STATUS_STOPPED;
  private boolean mBound = false;
  private boolean mStartRequested = false;

  private boolean showInfoToast = false;

  // Handles service connection events
  private final ServiceConnection mConnection = new ServiceConnection() {
    @Override
    public void onServiceConnected(ComponentName className, IBinder service) {
      Log.i(TAG, "Connected to video recording service.");
      VideoRecorderService.LocalBinder binder = (VideoRecorderService.LocalBinder) service;
      mVideoRecordingService = binder.getServerInstance();
      if (mVideoRecordingService.getRecordingStatus()) {
        mStartRequested = false;
        mRecordingStatus = STATUS_RECORDING;
      } else if (mStartRequested) {
        mStartRequested = false;
        mVideoRecordingService.startVideoRecording();
      } else {
        Log.i(TAG, "Service is running without recording, stopping it.");
        stopRecordingService();
      }
    }

    @Override
    public void onServiceDisconnected(ComponentName arg0) {
      Log.i(TAG, "Service disconnected");
      mVideoRecordingService = null;
      setStatus(STATUS_STOPPED);
    }
  };

  @Override
  public void onAttachedToEngine(@NonNull FlutterPluginBinding flutterPluginBinding) {
    Log.i(TAG, "Plugin attached to engine");
    mContext = flutterPluginBinding.getApplicationContext();

    channel = new MethodChannel(flutterPluginBinding.getBinaryMessenger(), "flutter_background_video_recorder");
    channel.setMethodCallHandler(this);

    eventChannel = new EventChannel(flutterPluginBinding.getBinaryMessenger(), "flutter_background_video_recorder_event");
    eventChannel.setStreamHandler(this);

    IntentFilter filter = new IntentFilter(RECORDING_RECEIVER);
    filter.addCategory(Intent.CATEGORY_DEFAULT);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      mContext.registerReceiver(this, filter, Context.RECEIVER_EXPORTED);
    } else {
      mContext.registerReceiver(this, filter);
    }
  }

  @Override
  public void onMethodCall(@NonNull MethodCall call, @NonNull Result result) {
    Log.d(TAG, "Method call received: " + call.method);

    switch (call.method) {
      case "getRecordingStatus":
        result.success(mRecordingStatus);
        break;
      case "startVideoRecording":
        if (mRecordingStatus == STATUS_STOPPED) {
          if (mActivity == null) {
            result.error(Integer.toString(12), "No activity", "Plugin is not attached to an activity");
            break;
          }
          checkPermissions();
          if (hasRecordingPermissions()) {
            startVideoRecordingService(call);
            Log.i(TAG, "Gravação iniciada");
            result.success(true);
          } else {
            Log.i(TAG, "Permissions not satisfied.");
            configurationCall = call;
            result.success(false);
          }
        } else {
          result.error(Integer.toString(10), "Recording in progress", "Recording already in progress");
        }
        break;
      case "stopVideoRecording":
        if (mRecordingStatus == STATUS_RECORDING && mVideoRecordingService != null) {
          String mVideoFileName = mVideoRecordingService.stopVideoRecording();
          unbindRecordingService();
          mVideoRecordingService = null;
          mRecordingStatus = STATUS_STOPPED;
          if (showInfoToast) {
            showToast("File saved: " + mVideoFileName);
          }
          result.success(mVideoFileName);
        } else {
          result.error(
                  Integer.toString(11),
                  "Recording stopped",
                  "Recording already stopped"
          );
        }
        break;
      case "resetVideoRecording":
        stopRecordingService();
        result.success(true);
        break;
      default:
        result.notImplemented();
        break;
    }
  }

  /**
   * Stops the recording service whatever state it is in and returns the plugin to
   * STOPPED, so a new recording can be started.
   */
  private void stopRecordingService() {
    mStartRequested = false;
    configurationCall = null;
    unbindRecordingService();
    mVideoRecordingService = null;
    mContext.stopService(new Intent(mContext, VideoRecorderService.class));
    setStatus(STATUS_STOPPED);
  }

  private void bindRecordingService(Intent intent) {
    if (mActivity == null || mBound) {
      return;
    }
    mBound = mActivity.bindService(intent, mConnection, BIND_AUTO_CREATE);
  }

  private void unbindRecordingService() {
    if (mActivity == null || !mBound) {
      return;
    }
    mBound = false;
    mActivity.unbindService(mConnection);
  }

  private void setStatus(int status) {
    mRecordingStatus = status;
    if (mEventSink == null) {
      Log.i(TAG, "Event sink is null");
      return;
    }
    mEventSink.success(status);
  }

  private void startVideoRecordingService(MethodCall call) {
    String videoFolderName = call.argument("videoFolderName");
    // Can take values "Rear camera" and "Front camera"
    String cameraFacing = call.argument("cameraFacing");
    String notificationTitle = call.argument("notificationTitle");
    String notificationText = call.argument("notificationText");
    showInfoToast = Objects.equals(call.argument("showToast"), "true");
    Intent backgroundServiceStartIntent = new Intent(mContext, VideoRecorderService.class);
    backgroundServiceStartIntent.putExtra("DirectoryName", videoFolderName);
    backgroundServiceStartIntent.putExtra("CameraFacing", cameraFacing);
    backgroundServiceStartIntent.putExtra("NotificationTitle", notificationTitle);
    backgroundServiceStartIntent.putExtra("NotificationText", notificationText);
    mRecordingStatus = STATUS_INITIALIZING;
    mStartRequested = true;
    mActivity.startForegroundService(backgroundServiceStartIntent);
    bindRecordingService(backgroundServiceStartIntent);
  }

  @Override
  public void onDetachedFromEngine(@NonNull FlutterPluginBinding binding) {
    Log.i(TAG, "Plugin detached from engine");
    channel.setMethodCallHandler(null);
    eventChannel.setStreamHandler(null);
    mContext.unregisterReceiver(this);
  }

  private static boolean hasPermissions(Context context, String... permissions) {
    if (context != null && permissions != null) {
      for (String permission: permissions) {
        if (ActivityCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) {
          return true;
        }
      }
    }
    return false;
  }

  private void checkPermissions() {
    Log.i(TAG, "Checking required permissions");
    // Android 28 (P or Pie) and lower versions need WRITE_EXTERNAL_STORAGE and READ_EXTERNAL_STORAGE permission to access file system.
    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
      final String[] rwPermissions = {
              Manifest.permission.WRITE_EXTERNAL_STORAGE,
              Manifest.permission.READ_EXTERNAL_STORAGE
      };
      if (FlutterBackgroundVideoRecorderPlugin.hasPermissions(mContext, rwPermissions)) {
        if (shouldShowRequestPermissionRationale(mActivity, Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
          showToast("Write permission is required to save videos");
        }
        if (shouldShowRequestPermissionRationale(mActivity, Manifest.permission.READ_EXTERNAL_STORAGE)) {
          showToast("Read permission is required to save videos");
        }
        ActivityCompat.requestPermissions(mActivity, rwPermissions, REQUEST_READ_WRITE_PERMISSION_RESULT);
      } else {
        Log.i(TAG, "Permissions granted: WRITE_EXTERNAL_STORAGE, READ_EXTERNAL_STORAGE");
        permissions.put("WRITE", true);
        permissions.put("READ", true);
      }
    }

    // Irrespective of Android version, the app needs permissions to CAMERA and RECORD_AUDIO
    final String[] caPermissions = {
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
    };
    if (FlutterBackgroundVideoRecorderPlugin.hasPermissions(mContext, caPermissions)) {
      if (shouldShowRequestPermissionRationale(mActivity, Manifest.permission.CAMERA)) {
        showToast("Camera permission is required to record videos");
      }
      if (shouldShowRequestPermissionRationale(mActivity, Manifest.permission.RECORD_AUDIO)) {
        showToast("Record audio permission is required to record audio");
      }
      ActivityCompat.requestPermissions(mActivity, caPermissions, REQUEST_CAMERA_AUDIO_PERMISSION_RESULT);
    } else {
      Log.i(TAG, "Permissions granted: CAMERA, RECORD_AUDIO");
      permissions.put("CAMERA", true);
      permissions.put("MIC", true);
    }
    Log.i(TAG, "Permission check complete.");
  }

  private boolean hasRecordingPermissions() {
    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
      return Boolean.TRUE.equals(permissions.get("WRITE"))
              && Boolean.TRUE.equals(permissions.get("READ"))
              && Boolean.TRUE.equals(permissions.get("MIC"))
              && Boolean.TRUE.equals(permissions.get("CAMERA"));
    } else {
      return Boolean.TRUE.equals(permissions.get("MIC"))
              && Boolean.TRUE.equals(permissions.get("CAMERA"));
    }
  }

  @Override
  public boolean onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
    if (grantResults.length == 0
            || (requestCode != REQUEST_CAMERA_AUDIO_PERMISSION_RESULT
                && requestCode != REQUEST_READ_WRITE_PERMISSION_RESULT)) {
      return false;
    }
    switch (requestCode) {
      case REQUEST_CAMERA_AUDIO_PERMISSION_RESULT:
        if (grantResults[0] != PackageManager.PERMISSION_GRANTED) {
          Toast.makeText(mContext, "Camera permission denied by user", Toast.LENGTH_SHORT).show();
        } else {
          this.permissions.put("CAMERA", true);
        }
        if (grantResults[1] != PackageManager.PERMISSION_GRANTED) {
          Toast.makeText(mContext, "Record audio permission denied by user", Toast.LENGTH_SHORT).show();
        } else {
          this.permissions.put("MIC", true);
        }
        break;
      case REQUEST_READ_WRITE_PERMISSION_RESULT:
        if (grantResults[0] != PackageManager.PERMISSION_GRANTED) {
          Toast.makeText(mContext, "Write permission denied by user", Toast.LENGTH_SHORT).show();
        } else {
          this.permissions.put("WRITE", true);
        }
        if (grantResults[1] != PackageManager.PERMISSION_GRANTED) {
          Toast.makeText(mContext, "Read permission denied by user", Toast.LENGTH_SHORT).show();
        } else {
          this.permissions.put("READ", true);
        }
    }
    if (configurationCall != null && hasRecordingPermissions() && mRecordingStatus == STATUS_STOPPED) {
      startVideoRecordingService(configurationCall);
      configurationCall = null;
    }
    return true;
  }

  private void showToast(@NonNull String content) {
    Toast.makeText(mContext, content, Toast.LENGTH_SHORT).show();
  }

  @Override
  public void onAttachedToActivity(@NonNull ActivityPluginBinding binding) {
    Log.i(TAG, "Plugin attached to activity");
    mActivity = binding.getActivity();
    binding.addRequestPermissionsResultListener(this);

    if (isServiceRunning()) {
      bindRecordingService(new Intent(mContext, VideoRecorderService.class));
    }
  }

  @Override
  public void onDetachedFromActivityForConfigChanges() {
    Log.i(TAG, "Plugin detached from activity for config changes");
    unbindRecordingService();
    mActivity = null;
  }

  @Override
  public void onReattachedToActivityForConfigChanges(@NonNull ActivityPluginBinding binding) {
    Log.i(TAG, "Plugin reattached to activity for config changes");
    mActivity = binding.getActivity();
    binding.addRequestPermissionsResultListener(this);

    if (isServiceRunning()) {
      bindRecordingService(new Intent(mContext, VideoRecorderService.class));
    }
  }

  @Override
  public void onDetachedFromActivity() {
    Log.i(TAG, "Plugin detached from activity");
    unbindRecordingService();
    mActivity = null;
  }

  @Override
  public void onListen(Object arguments, EventChannel.EventSink events) {
    mEventSink = events;
  }

  @Override
  public void onCancel(Object arguments) {
    mEventSink = null;
  }

  @Override
  public void onReceive(Context context, Intent intent) {
    Log.i(TAG, "Broadcast received!");
    String message = intent.getStringExtra("msg");
    String code = intent.getStringExtra("code");

    if (showInfoToast) {
      Toast.makeText(mContext, message, Toast.LENGTH_SHORT).show();
    }
    Log.i(TAG, "Received code " + code + " with message: " + message);
    if (code == null) {
      Toast.makeText(mContext, "Illegal broadcast received", Toast.LENGTH_SHORT).show();
      return;
    }
    switch (code) {
      case "RECORDING":
        setStatus(STATUS_RECORDING);
        break;
      case "STOPPED":
        setStatus(STATUS_STOPPED);
        break;
      case "INITIALIZING":
        setStatus(STATUS_INITIALIZING);
        break;
      case "EXCEPTION":
        setStatus(STATUS_EXCEPTION);
        stopRecordingService();
        break;
      default:
        Toast.makeText(mContext, "Illegal broadcast received", Toast.LENGTH_SHORT).show();
    }
  }

  @SuppressWarnings("deprecation")
  private boolean isServiceRunning() {
    ActivityManager manager = (ActivityManager) mContext.getSystemService(Context.ACTIVITY_SERVICE);
    for (ActivityManager.RunningServiceInfo service : manager.getRunningServices(Integer.MAX_VALUE)) {
      if (VideoRecorderService.class.getName().equals(service.service.getClassName())) {
        return true;
      }
    }
    return false;
  }
}
