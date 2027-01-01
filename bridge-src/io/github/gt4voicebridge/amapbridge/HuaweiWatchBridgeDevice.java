package io.github.gt4voicebridge.amapbridge;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import com.amap.bundle.wearable.connect.config.BizDeviceConfig;
import com.amap.bundle.wearable.connect.model.DeviceInfo;
import com.amap.bundle.wearable.connect.sdk.BaseDevice;
import com.amap.bundle.wearable.connect.sdk.inter.IDevice;
import com.amap.bundle.wearable.connect.sdk.inter.IDeviceSendCallback;
import com.huawei.hmf.tasks.OnFailureListener;
import com.huawei.hmf.tasks.OnSuccessListener;
import com.huawei.wearengine.HiWear;
import com.huawei.wearengine.auth.AuthCallback;
import com.huawei.wearengine.auth.AuthClient;
import com.huawei.wearengine.auth.Permission;
import com.huawei.wearengine.client.ServiceConnectionListener;
import com.huawei.wearengine.client.WearEngineClient;
import com.huawei.wearengine.device.Device;
import com.huawei.wearengine.device.DeviceClient;
import com.huawei.wearengine.p2p.Message;
import com.huawei.wearengine.p2p.P2pClient;
import com.huawei.wearengine.p2p.PingCallback;
import com.huawei.wearengine.p2p.Receiver;
import com.huawei.wearengine.p2p.SendCallback;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONException;
import org.json.JSONObject;

public class HuaweiWatchBridgeDevice extends BaseDevice {
    private static final String TAG = "GT4AmapBridge";
    private static final int CONNECT_SUCCESS = 1;
    private static final int CONNECT_FAILED = 2;
    private static final int WATCH_APP_EXIT = 600;
    private static final int SEND_SUCCESS = 1;
    private static final int SEND_FAILED = 2;
    private static final int PING_APP_RUNNING = 202;
    private static final int SEND_RESULT_SUCCESS = 207;

    private static final int ERR_HAS_AVAILABLE_FAIL = 601;
    private static final int ERR_DEVICE_CLIENT_NULL = 602;
    private static final int ERR_P2P_CLIENT_NULL = 603;
    private static final int ERR_AUTH_CLIENT_NULL = 604;
    private static final int ERR_SEND_FAIL = 605;
    private static final int ERR_GET_DEVICES_FAIL = 120;
    private static final int ERR_NO_CONNECTED_DEVICE = 121;
    private static final int ERR_CHECK_PERM_FAIL = 102;
    private static final int ERR_REQUEST_PERM_FAIL = 103;
    private static final int ERR_USER_CANCEL = 104;
    private static final int ERR_NOT_ALL_PERM = 105;

    private static final Object AUTH_LOCK = new Object();
    private static final AtomicBoolean AUTH_IN_FLIGHT = new AtomicBoolean(false);
    private static final List<AuthWaiter> AUTH_WAITERS = new ArrayList<AuthWaiter>();

    private final Context mAppContext;
    private final String mPeerPkgName;
    private final String mPeerFingerPrint;
    private final boolean mIsLatestModel;
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private volatile Device mDevice;
    private volatile Device mRegisteredDevice;
    private volatile Receiver mReceiver;
    private volatile String mLastMsg = "";
    private volatile String mHostVersionName = "";

    private final AtomicBoolean mPingOk = new AtomicBoolean(false);
    private final AtomicBoolean mWatchAppRunning = new AtomicBoolean(true);
    private final AtomicBoolean mConnected = new AtomicBoolean(false);
    private final AtomicBoolean mFirstTxLogged = new AtomicBoolean(false);
    private final AtomicBoolean mFirstSendOkLogged = new AtomicBoolean(false);

    private interface DeviceCallback {
        void onSuccess(Device device);
        void onFailure(int code, Exception e);
    }

    private interface AuthWaiter {
        void onGranted();
        void onFailed(int code, Exception e);
    }

    public HuaweiWatchBridgeDevice(
            DeviceInfo deviceInfo,
            Context appContext,
            String peerPkgName,
            String peerFingerPrint,
            boolean isLatestModel) {
        super(deviceInfo);
        this.mAppContext = appContext.getApplicationContext() != null
                ? appContext.getApplicationContext() : appContext;
        this.mPeerPkgName = peerPkgName;
        this.mPeerFingerPrint = peerFingerPrint;
        this.mIsLatestModel = isLatestModel;
        Log.i(TAG, "Created HuaweiWatchBridgeDevice peer=" + peerPkgName
                + " latest=" + isLatestModel
                + " configId=" + (deviceInfo != null && deviceInfo.c != null ? deviceInfo.c.a : "null"));
    }

    private P2pClient createP2pClient() {
        try {
            P2pClient client = HiWear.getP2pClient(mAppContext);
            if (client != null) {
                client.setPeerPkgName(mPeerPkgName);
                client.setPeerFingerPrint(mPeerFingerPrint);
            }
            return client;
        } catch (Throwable t) {
            Log.e(TAG, "getP2pClient failed for " + mPeerPkgName, t);
            return null;
        }
    }

    private DeviceClient getDeviceClient() {
        try {
            return HiWear.getDeviceClient(mAppContext);
        } catch (Throwable t) {
            Log.e(TAG, "getDeviceClient failed", t);
            return null;
        }
    }

    private AuthClient getAuthClient() {
        try {
            return HiWear.getAuthClient(mAppContext);
        } catch (Throwable t) {
            Log.e(TAG, "getAuthClient failed", t);
            return null;
        }
    }

    private String getHostVersionName() {
        String cached = mHostVersionName;
        if (!TextUtils.isEmpty(cached)) {
            return cached;
        }
        try {
            PackageInfo pi = mAppContext.getPackageManager()
                    .getPackageInfo(mAppContext.getPackageName(), 0);
            if (pi != null && pi.versionName != null) {
                mHostVersionName = pi.versionName;
                return mHostVersionName;
            }
        } catch (Throwable t) {
            Log.w(TAG, "getHostVersionName failed: " + t.getMessage());
        }
        return "";
    }

    private String formatMsg(String msg) {
        Device dev = mDevice;
        String devName = (dev != null && dev.getName() != null) ? dev.getName() : "";
        String manufacturer = (this.a != null && this.a.b != null) ? this.a.b : "HUAWEI";
        JSONObject jo = new JSONObject();
        try {
            jo.put("msg", msg != null ? msg : "");
            jo.put("manufacturer", manufacturer);
            jo.put("device_name", devName);
        } catch (JSONException ignored) {
        }
        return jo.toString();
    }

    private void notifyConnect(final int code, final String msg) {
        mExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    HuaweiWatchBridgeDevice.this.b.onConnect(HuaweiWatchBridgeDevice.this, code, msg);
                } catch (Throwable t) {
                    Log.e(TAG, "notifyConnect failed code=" + code, t);
                }
            }
        });
    }

    private void notifySupport(final IDevice.Callback callback, final boolean supported) {
        if (callback == null) {
            return;
        }
        mExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    callback.onCallback(supported);
                } catch (Throwable t) {
                    Log.e(TAG, "notifySupport failed", t);
                }
            }
        });
    }

    private void resolveConnectedDevice(final DeviceCallback callback) {
        DeviceClient deviceClient = getDeviceClient();
        if (deviceClient == null) {
            callback.onFailure(ERR_DEVICE_CLIENT_NULL, new Exception("DeviceClient is null"));
            return;
        }
        Log.i(TAG, "checkAvailableDevices peer=" + mPeerPkgName);
        deviceClient.hasAvailableDevices()
                .addOnSuccessListener(new OnSuccessListener<Boolean>() {
                    @Override
                    public void onSuccess(Boolean available) {
                        Log.i(TAG, "hasAvailableDevices=" + available + " peer=" + mPeerPkgName);
                        if (Boolean.TRUE.equals(available)) {
                            ensurePermissionsThenFetchDevice(callback);
                        } else {
                            callback.onFailure(ERR_HAS_AVAILABLE_FAIL, new Exception("no available devices"));
                        }
                    }
                })
                .addOnFailureListener(new OnFailureListener() {
                    @Override
                    public void onFailure(Exception e) {
                        Log.w(TAG, "hasAvailableDevices failed: " + (e != null ? e.getMessage() : "null"));
                        callback.onFailure(ERR_HAS_AVAILABLE_FAIL, e);
                    }
                });
    }

    private void ensurePermissionsThenFetchDevice(final DeviceCallback callback) {
        final AuthClient authClient = getAuthClient();
        if (authClient == null) {
            callback.onFailure(ERR_AUTH_CLIENT_NULL, new Exception("AuthClient is null"));
            return;
        }
        final Permission[] perms = new Permission[] {Permission.DEVICE_MANAGER, Permission.NOTIFY};
        authClient.checkPermissions(perms)
                .addOnSuccessListener(new OnSuccessListener<Boolean[]>() {
                    @Override
                    public void onSuccess(Boolean[] results) {
                        boolean allGranted = results != null
                                && results.length == 2
                                && Boolean.TRUE.equals(results[0])
                                && Boolean.TRUE.equals(results[1]);
                        Log.i(TAG, "checkPermissions allGranted=" + allGranted + " peer=" + mPeerPkgName);
                        if (allGranted) {
                            fetchBondedConnectedDevice(callback);
                            return;
                        }
                        requestPermissionsDedup(authClient, perms, new AuthWaiter() {
                            @Override
                            public void onGranted() {
                                fetchBondedConnectedDevice(callback);
                            }

                            @Override
                            public void onFailed(int code, Exception e) {
                                callback.onFailure(code, e);
                            }
                        });
                    }
                })
                .addOnFailureListener(new OnFailureListener() {
                    @Override
                    public void onFailure(Exception e) {
                        Log.w(TAG, "checkPermissions failed: " + (e != null ? e.getMessage() : "null"));
                        callback.onFailure(ERR_CHECK_PERM_FAIL, e);
                    }
                });
    }

    private void requestPermissionsDedup(AuthClient authClient, final Permission[] perms, AuthWaiter waiter) {
        boolean shouldLaunch;
        synchronized (AUTH_LOCK) {
            AUTH_WAITERS.add(waiter);
            shouldLaunch = AUTH_IN_FLIGHT.compareAndSet(false, true);
        }
        if (!shouldLaunch) {
            Log.i(TAG, "Permission request already in flight; queued waiter peer=" + mPeerPkgName);
            return;
        }
        Log.i(TAG, "Requesting WearEngine permissions (DEVICE_MANAGER, NOTIFY) peer=" + mPeerPkgName);
        authClient.requestPermission(new AuthCallback() {
            @Override
            public void onOk(Permission[] granted) {
                int len = granted != null ? granted.length : 0;
                Log.i(TAG, "requestPermission onOk granted=" + len + "/" + perms.length);
                if (len == perms.length) {
                    completeAuthWaiters(true, 0, null);
                } else {
                    completeAuthWaiters(false, ERR_NOT_ALL_PERM,
                            new Exception("user not all permissions to open"));
                }
            }

            @Override
            public void onCancel() {
                Log.w(TAG, "requestPermission onCancel");
                completeAuthWaiters(false, ERR_USER_CANCEL,
                        new Exception("user cancel request permissions"));
            }
        }, perms).addOnSuccessListener(new OnSuccessListener<Void>() {
            @Override
            public void onSuccess(Void unused) {
                Log.i(TAG, "requestPermission prompt dispatched");
            }
        }).addOnFailureListener(new OnFailureListener() {
            @Override
            public void onFailure(Exception e) {
                Log.w(TAG, "requestPermission dispatch failed: " + (e != null ? e.getMessage() : "null"));
                completeAuthWaiters(false, ERR_REQUEST_PERM_FAIL, e);
            }
        });
    }

    private void completeAuthWaiters(boolean granted, int code, Exception e) {
        List<AuthWaiter> snapshot;
        synchronized (AUTH_LOCK) {
            AUTH_IN_FLIGHT.set(false);
            snapshot = new ArrayList<AuthWaiter>(AUTH_WAITERS);
            AUTH_WAITERS.clear();
        }
        for (AuthWaiter w : snapshot) {
            if (granted) {
                w.onGranted();
            } else {
                w.onFailed(code, e);
            }
        }
    }

    private void fetchBondedConnectedDevice(final DeviceCallback callback) {
        DeviceClient deviceClient = getDeviceClient();
        if (deviceClient == null) {
            callback.onFailure(ERR_DEVICE_CLIENT_NULL, new Exception("DeviceClient is null"));
            return;
        }
        deviceClient.getBondedDevices()
                .addOnSuccessListener(new OnSuccessListener<List<Device>>() {
                    @Override
                    public void onSuccess(List<Device> devices) {
                        int size = devices != null ? devices.size() : 0;
                        Log.i(TAG, "getBondedDevices size=" + size + " peer=" + mPeerPkgName);
                        if (devices != null) {
                            for (Device d : devices) {
                                if (d != null && d.isConnected()) {
                                    Log.i(TAG, "Found connected watch: " + d.getName()
                                            + " model=" + d.getModel());
                                    callback.onSuccess(d);
                                    return;
                                }
                            }
                        }
                        callback.onFailure(ERR_NO_CONNECTED_DEVICE, new Exception("no connected device"));
                    }
                })
                .addOnFailureListener(new OnFailureListener() {
                    @Override
                    public void onFailure(Exception e) {
                        Log.w(TAG, "getBondedDevices failed: " + (e != null ? e.getMessage() : "null"));
                        callback.onFailure(ERR_GET_DEVICES_FAIL, e);
                    }
                });
    }

    private void checkAppVersion(Device device, final int minVersion, final IDevice.Callback callback) {
        P2pClient p2p = createP2pClient();
        if (device == null || p2p == null) {
            notifySupport(callback, false);
            return;
        }
        p2p.getAppVersion(device, mPeerPkgName)
                .addOnSuccessListener(new OnSuccessListener<Integer>() {
                    @Override
                    public void onSuccess(Integer ver) {
                        int v = ver != null ? ver : -1;
                        boolean ok = v >= minVersion;
                        Log.i(TAG, "getAppVersion peer=" + mPeerPkgName + " ver=" + v
                                + " min=" + minVersion + " ok=" + ok);
                        notifySupport(callback, ok);
                    }
                })
                .addOnFailureListener(new OnFailureListener() {
                    @Override
                    public void onFailure(Exception e) {
                        Log.w(TAG, "getAppVersion failed peer=" + mPeerPkgName + ": "
                                + (e != null ? e.getMessage() : "null"));
                        notifySupport(callback, false);
                    }
                });
    }

    private void checkAppInstalled(Device device) {
        P2pClient p2p = createP2pClient();
        if (p2p == null) {
            Log.w(TAG, "isAppInstalled: P2pClient is null");
            notifyConnect(CONNECT_FAILED, formatMsg("P2pClient is null"));
            return;
        }
        p2p.isAppInstalled(device, mPeerPkgName)
                .addOnSuccessListener(new OnSuccessListener<Boolean>() {
                    @Override
                    public void onSuccess(Boolean installed) {
                        boolean ok = Boolean.TRUE.equals(installed);
                        Log.i(TAG, "isAppInstalled peer=" + mPeerPkgName + " installed=" + ok);
                        if (ok) {
                            mConnected.set(true);
                            mWatchAppRunning.set(true);
                            notifyConnect(CONNECT_SUCCESS, formatMsg("connect_success"));
                        } else {
                            notifyConnect(CONNECT_FAILED, formatMsg("connect_failed"));
                        }
                    }
                })
                .addOnFailureListener(new OnFailureListener() {
                    @Override
                    public void onFailure(Exception e) {
                        String msg = e != null ? e.getMessage() : "";
                        Log.w(TAG, "isAppInstalled failed peer=" + mPeerPkgName + ": " + msg);
                        notifyConnect(CONNECT_FAILED, formatMsg(msg));
                    }
                });
    }

    private void ensureReceiverRegistered(P2pClient p2p, Device device) {
        if (p2p == null || device == null || !device.isConnected()) {
            return;
        }
        if (mReceiver != null && mRegisteredDevice == device) {
            return;
        }
        Receiver receiver = new Receiver() {
            @Override
            public void onReceiveMessage(Message message) {
                if (message == null || message.getType() != Message.MESSAGE_TYPE_DATA) {
                    return;
                }
                byte[] data = message.getData();
                if (data == null) {
                    return;
                }
                String text = new String(data, StandardCharsets.UTF_8);
                Log.i(TAG, "RX peer=" + mPeerPkgName + " msg=" + text);
                handleWatchMessage(text);
            }
        };
        mReceiver = receiver;
        mRegisteredDevice = device;
        p2p.registerReceiver(device, receiver)
                .addOnSuccessListener(new OnSuccessListener<Void>() {
                    @Override
                    public void onSuccess(Void unused) {
                        Log.i(TAG, "registerReceiver success peer=" + mPeerPkgName);
                    }
                })
                .addOnFailureListener(new OnFailureListener() {
                    @Override
                    public void onFailure(Exception e) {
                        Log.w(TAG, "registerReceiver failed peer=" + mPeerPkgName + ": "
                                + (e != null ? e.getMessage() : "null"));
                    }
                });
    }

    private void handleWatchMessage(String text) {
        if (TextUtils.isEmpty(text)) {
            return;
        }
        try {
            final JSONObject json = new JSONObject(text);
            String type = json.optString("type");
            if ("start".equals(type)) {
                mWatchAppRunning.set(true);
                if (!mPingOk.getAndSet(true)) {
                    notifyConnect(CONNECT_SUCCESS, formatMsg("connect_success"));
                }
                mMainHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        String last = mLastMsg;
                        if (!TextUtils.isEmpty(last)) {
                            send(last, null);
                        }
                    }
                }, 2000L);
            } else if ("exit".equals(type)) {
                mWatchAppRunning.set(false);
                mPingOk.set(false);
                notifyConnect(WATCH_APP_EXIT, formatMsg("watch_app_exit"));
            } else {
                mExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            HuaweiWatchBridgeDevice.this.b.onReceive(HuaweiWatchBridgeDevice.this, json);
                        } catch (Throwable t) {
                            Log.e(TAG, "onReceive dispatch failed", t);
                        }
                    }
                });
            }
        } catch (JSONException e) {
            Log.w(TAG, "handleWatchMessage invalid JSON: " + text);
        }
    }

    private void sendFormatted(String rawMsg, final IDeviceSendCallback callback) {
        Device dev = mDevice;
        P2pClient p2p = createP2pClient();
        if (p2p == null) {
            if (callback != null) {
                callback.onSendCallback(SEND_FAILED, formatMsg("P2pClient is null"));
            }
            return;
        }
        String watchJson = "";
        try {
            JSONObject root = new JSONObject(rawMsg);
            JSONObject inner = root.getJSONObject("message");
            root.put("status", inner.opt("status"));
            root.put("icon", inner.opt("icon"));
            root.put("first_desc", inner.opt("first_desc"));
            root.put("second_desc", inner.opt("second_desc"));
            root.put("version_name", getHostVersionName());
            if (mIsLatestModel && inner.has("isArrived") && !inner.isNull("isArrived")) {
                root.put("isArrived", inner.opt("isArrived"));
            }
            watchJson = root.toString();
        } catch (Exception e) {
            Log.w(TAG, "sendFormatted JSON transform failed: " + e.getMessage());
        }
        if (mFirstTxLogged.compareAndSet(false, true)) {
            Log.i(TAG, "TX first packet peer=" + mPeerPkgName + " len=" + watchJson.length());
        }
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "TX peer=" + mPeerPkgName + " watchJson=" + watchJson);
        }
        if (dev == null || !dev.isConnected()) {
            if (callback != null) {
                callback.onSendCallback(SEND_FAILED, formatMsg("device is null or no connected"));
            }
            return;
        }
        Message message = new Message.Builder()
                .setPayload(watchJson.getBytes(StandardCharsets.UTF_8))
                .build();
        p2p.send(dev, message, new SendCallback() {
            @Override
            public void onSendResult(int resultCode) {
                if (resultCode == SEND_RESULT_SUCCESS) {
                    if (mFirstSendOkLogged.compareAndSet(false, true)) {
                        Log.i(TAG, "send confirmed onSendResult=207 peer=" + mPeerPkgName);
                    } else if (Log.isLoggable(TAG, Log.DEBUG)) {
                        Log.d(TAG, "send onSendResult=207 peer=" + mPeerPkgName);
                    }
                } else {
                    Log.w(TAG, "send onSendResult=" + resultCode + " peer=" + mPeerPkgName);
                }
                if (callback != null) {
                    callback.onSendCallback(SEND_SUCCESS, formatMsg("send_success"));
                }
            }

            @Override
            public void onSendProgress(long progress) {
            }
        }).addOnSuccessListener(new OnSuccessListener<Void>() {
            @Override
            public void onSuccess(Void unused) {
                if (Log.isLoggable(TAG, Log.DEBUG)) {
                    Log.d(TAG, "send task dispatched peer=" + mPeerPkgName);
                }
            }
        }).addOnFailureListener(new OnFailureListener() {
            @Override
            public void onFailure(Exception e) {
                String em = e != null ? e.getMessage() : "";
                Log.w(TAG, "send failed peer=" + mPeerPkgName + ": " + em);
                if (callback != null) {
                    callback.onSendCallback(SEND_FAILED, formatMsg(em));
                }
            }
        });
    }

    @Override
    public String getDeviceType() {
        return "watch";
    }

    @Override
    public boolean isConnected() {
        return mConnected.get();
    }

    @Override
    public void isSupport(BizDeviceConfig config, final IDevice.Callback callback) {
        if (callback == null) {
            return;
        }
        if (config == null) {
            notifySupport(callback, false);
            return;
        }
        final int minVersion = config.b;
        Device dev = mDevice;
        if (dev != null) {
            checkAppVersion(dev, minVersion, callback);
            return;
        }
        resolveConnectedDevice(new DeviceCallback() {
            @Override
            public void onSuccess(Device device) {
                if (device != null) {
                    mDevice = device;
                    checkAppVersion(device, minVersion, callback);
                } else {
                    notifySupport(callback, false);
                }
            }

            @Override
            public void onFailure(int code, Exception e) {
                Log.w(TAG, "isSupport resolve failed code=" + code + " err="
                        + (e != null ? e.getMessage() : "null"));
                notifySupport(callback, false);
            }
        });
    }

    @Override
    public void connect() {
        Device dev = mDevice;
        if (dev != null && dev.isConnected()) {
            checkAppInstalled(dev);
            return;
        }
        resolveConnectedDevice(new DeviceCallback() {
            @Override
            public void onSuccess(Device device) {
                if (device != null && device.isConnected()) {
                    mDevice = device;
                    checkAppInstalled(device);
                } else {
                    notifyConnect(CONNECT_FAILED, formatMsg("Device is null"));
                }
            }

            @Override
            public void onFailure(int code, Exception e) {
                String msg = e != null ? e.getMessage() : "";
                Log.w(TAG, "connect resolve failed code=" + code + " err=" + msg);
                notifyConnect(CONNECT_FAILED, formatMsg(msg));
            }
        });
    }

    @Override
    public void send(final String msg, final IDeviceSendCallback callback) {
        if (TextUtils.isEmpty(msg)) {
            if (callback != null) {
                callback.onSendCallback(SEND_SUCCESS, formatMsg("msg is empty"));
            }
            return;
        }
        Device dev = mDevice;
        if (dev == null || !mConnected.get()) {
            Log.w(TAG, "send skipped: device is null or not connected peer=" + mPeerPkgName);
            if (callback != null) {
                callback.onSendCallback(SEND_FAILED, formatMsg("device is null or no connected"));
            }
            return;
        }
        if (!mWatchAppRunning.get()) {
            Log.i(TAG, "send skipped: watch app exited peer=" + mPeerPkgName);
            return;
        }
        boolean watchSyncAllowed = true;
        try {
            JSONObject jo = new JSONObject(msg);
            if (jo.has("watchSyncAllowed") && !jo.isNull("watchSyncAllowed")) {
                watchSyncAllowed = jo.getBoolean("watchSyncAllowed");
            }
        } catch (JSONException e) {
            Log.w(TAG, "watchSyncAllowed parse err: " + e.getMessage());
        }
        if (!watchSyncAllowed) {
            Log.i(TAG, "send skipped: watchSyncAllowed=false peer=" + mPeerPkgName);
            return;
        }
        mLastMsg = msg;
        if (mPingOk.get()) {
            sendFormatted(msg, callback);
            return;
        }
        P2pClient p2p = createP2pClient();
        if (p2p == null) {
            if (callback != null) {
                callback.onSendCallback(SEND_FAILED, formatMsg("P2pClient is null"));
            }
            return;
        }
        ensureReceiverRegistered(p2p, dev);
        Log.i(TAG, "ping watch app peer=" + mPeerPkgName);
        p2p.ping(dev, new PingCallback() {
            @Override
            public void onPingResult(int errCode) {
                Log.i(TAG, "onPingResult errCode=" + errCode + " peer=" + mPeerPkgName);
                if (errCode == PING_APP_RUNNING) {
                    mPingOk.set(true);
                    sendFormatted(msg, callback);
                } else {
                    if (callback != null) {
                        callback.onSendCallback(SEND_FAILED, formatMsg("ping watch app fail: " + errCode));
                    }
                }
            }
        }).addOnFailureListener(new OnFailureListener() {
            @Override
            public void onFailure(Exception e) {
                String em = e != null ? e.getMessage() : "";
                Log.w(TAG, "ping failed peer=" + mPeerPkgName + ": " + em);
                if (callback != null) {
                    callback.onSendCallback(SEND_FAILED, formatMsg(em));
                }
            }
        });
    }

    @Override
    public void sendNotify(String title, String content) {
    }

    @Override
    public void disconnect() {
        Log.i(TAG, "disconnect peer=" + mPeerPkgName);
        Receiver rec = mReceiver;
        mReceiver = null;
        mRegisteredDevice = null;
        if (rec != null) {
            P2pClient p2p = createP2pClient();
            if (p2p != null) {
                try {
                    p2p.unregisterReceiver(rec);
                } catch (Throwable t) {
                    Log.w(TAG, "unregisterReceiver error: " + t.getMessage());
                }
            }
        }
        mPingOk.set(false);
        mConnected.set(false);
        mWatchAppRunning.set(true);
        mFirstTxLogged.set(false);
        mFirstSendOkLogged.set(false);
        try {
            if (this.b != null && this.b.a != null) {
                this.b.a.clear();
            }
        } catch (Throwable ignored) {
        }
        try {
            WearEngineClient client = HiWear.getWearEngineClient(mAppContext, new ServiceConnectionListener() {
                @Override
                public void onServiceConnect() {
                }

                @Override
                public void onServiceDisconnect() {
                }
            });
            if (client != null) {
                client.unregisterServiceConnectionListener();
                client.releaseConnection();
            }
        } catch (Throwable t) {
            Log.w(TAG, "releaseConnection error: " + t.getMessage());
        }
        mDevice = null;
    }
}
