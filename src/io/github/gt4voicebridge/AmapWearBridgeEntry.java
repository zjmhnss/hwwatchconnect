package io.github.gt4voicebridge;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import dalvik.system.InMemoryDexClassLoader;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.json.JSONObject;

public final class AmapWearBridgeEntry {
    private static final String TAG = "GT4AmapBridge";
    public static final String TARGET_PKG = "com.autonavi.minimap";

    private static final String BRIDGE_ASSET = "assets/amap_wear_bridge.dex";
    private static final String BRIDGE_DEVICE_CLS =
            "io.github.gt4voicebridge.amapbridge.HuaweiWatchBridgeDevice";
    private static final String CLIENT_HUB_CLS = "com.huawei.wearengine.ClientHubActivity";
    private static final int REQ_CODE_CLIENT_HUB = 19900;

    private static final String CLS_DEVICE_FACTORY = "com.amap.bundle.wearable.connect.DeviceFactory";
    private static final String CLS_BIZ_DEVICE_CONFIG = "com.amap.bundle.wearable.connect.config.BizDeviceConfig";
    private static final String CLS_BASE_DEVICE = "com.amap.bundle.wearable.connect.sdk.BaseDevice";
    private static final String CLS_DEVICE_INFO = "com.amap.bundle.wearable.connect.model.DeviceInfo";

    private static final String CONFIG_HUAWEI_WATCH = "third_sdk_huawei_watch";
    private static final String PEER_PKG_GT = "com.autonavi.watch";
    private static final String PEER_FP_GT =
            "com.autonavi.watch_BEaXNlpMeNPgQhf1muIVqcJ+5+ffrl3Eqbxn5Tj7G5C2lrqL1QgO2AgHm85+hEgHD32nEXtktQuRi8mXCAxpwfk=";

    private static final String CONFIG_HUAWEI_WATCH_LATEST = "third_sdk_huawei_watch_latest_model";
    private static final String PEER_PKG_LATEST = "com.amap.app.watch";
    private static final String PEER_FP_LATEST = "6917614259435309821";

    private static volatile String sModulePath;
    private static volatile ClassLoader sBridgeClassLoader;
    private static volatile Constructor<?> sBridgeCtor;
    private static volatile Constructor<?> sDeviceInfoCtor;
    private static volatile Application sApp;
    private static volatile WeakReference<Activity> sTopActivity = new WeakReference<Activity>(null);
    private static volatile boolean sLifecycleInstalled = false;

    private static volatile Handler sMainHandler;
    private static final ThreadLocal<Boolean> REDIRECT_GUARD = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static Handler getMainHandler() {
        Handler h = sMainHandler;
        if (h == null) {
            Looper looper = Looper.getMainLooper();
            if (looper != null) {
                h = new Handler(looper);
                sMainHandler = h;
            }
        }
        return h;
    }

    private AmapWearBridgeEntry() {
    }

    public static void setModulePath(String path) {
        sModulePath = path;
    }

    private static void logI(String msg) {
        Log.i(TAG, msg);
        XposedBridge.log("[" + TAG + "] " + msg);
    }

    private static void logW(String msg) {
        Log.w(TAG, msg);
        XposedBridge.log("[" + TAG + "] WARN: " + msg);
    }

    private static void logE(String msg, Throwable t) {
        Log.e(TAG, msg, t);
        XposedBridge.log("[" + TAG + "] ERROR: " + msg + (t != null ? " -> " + t : ""));
        if (t != null) {
            XposedBridge.log(t);
        }
    }

    public static void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        // Only hook main process; skip :channel, :push, :location, etc.
        if (!TARGET_PKG.equals(lpparam.processName)) {
            return;
        }
        logI("Loaded in Amap main process: " + lpparam.processName);
        installActivityTracker();
        installClientHubRedirect();
        installDeviceFactoryHook(lpparam.classLoader);
    }

    private static void installActivityTracker() {
        try {
            XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Application) {
                        Application app = (Application) param.thisObject;
                        registerLifecycle(app);
                    }
                }
            });
            logI("Hooked Application.onCreate for Activity tracking");
        } catch (Throwable t) {
            logW("Failed hooking Application.onCreate: " + t.getMessage());
        }
    }

    private static void registerLifecycle(Application app) {
        if (app == null) {
            return;
        }
        sApp = app;
        if (sLifecycleInstalled) {
            return;
        }
        sLifecycleInstalled = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
            }

            @Override
            public void onActivityStarted(Activity activity) {
            }

            @Override
            public void onActivityResumed(Activity activity) {
                sTopActivity = new WeakReference<Activity>(activity);
            }

            @Override
            public void onActivityPaused(Activity activity) {
                Activity cur = sTopActivity.get();
                if (cur == activity) {
                    sTopActivity = new WeakReference<Activity>(null);
                }
            }

            @Override
            public void onActivityStopped(Activity activity) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
            }
        });
        logI("Registered ActivityLifecycleCallbacks on " + app.getClass().getName());
    }

    private static Context getAppContext() {
        Application app = sApp;
        if (app != null) {
            return app.getApplicationContext() != null ? app.getApplicationContext() : app;
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method currentApp = at.getDeclaredMethod("currentApplication");
            Object res = currentApp.invoke(null);
            if (res instanceof Application) {
                registerLifecycle((Application) res);
                Application a = (Application) res;
                return a.getApplicationContext() != null ? a.getApplicationContext() : a;
            }
        } catch (Throwable t) {
            logW("ActivityThread.currentApplication failed: " + t.getMessage());
        }
        try {
            Class<?> amapGlobal = Class.forName("com.autonavi.amap.app.AMapAppGlobal");
            Method getApp = amapGlobal.getDeclaredMethod("getApplication");
            Object res = getApp.invoke(null);
            if (res instanceof Application) {
                registerLifecycle((Application) res);
                Application a = (Application) res;
                return a.getApplicationContext() != null ? a.getApplicationContext() : a;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Activity findTopActivity() {
        Activity top = sTopActivity.get();
        if (top != null && !top.isFinishing() && !top.isDestroyed()) {
            return top;
        }
        // Fallback: inspect ActivityThread.currentActivityThread().mActivities
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object at = atCls.getDeclaredMethod("currentActivityThread").invoke(null);
            if (at == null) {
                return null;
            }
            Field mActivitiesField = atCls.getDeclaredField("mActivities");
            mActivitiesField.setAccessible(true);
            Object mapObj = mActivitiesField.get(at);
            if (!(mapObj instanceof Map)) {
                return null;
            }
            Map<?, ?> map = (Map<?, ?>) mapObj;
            Activity candidate = null;
            for (Object rec : map.values()) {
                if (rec == null) {
                    continue;
                }
                Field pausedF = rec.getClass().getDeclaredField("paused");
                pausedF.setAccessible(true);
                Field actF = rec.getClass().getDeclaredField("activity");
                actF.setAccessible(true);
                Object actObj = actF.get(rec);
                if (actObj instanceof Activity) {
                    Activity a = (Activity) actObj;
                    if (!a.isFinishing() && !a.isDestroyed()) {
                        if (!pausedF.getBoolean(rec)) {
                            return a;
                        }
                        candidate = a;
                    }
                }
            }
            return candidate;
        } catch (Throwable t) {
            logW("findTopActivity fallback failed: " + t.getMessage());
            return null;
        }
    }

    private static void installClientHubRedirect() {
        final XC_MethodHook redirectHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(REDIRECT_GUARD.get())) {
                    return;
                }
                if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Intent)) {
                    return;
                }
                Intent intent = (Intent) param.args[0];
                if (intent.getComponent() == null
                        || !CLIENT_HUB_CLS.equals(intent.getComponent().getClassName())) {
                    return;
                }
                param.setResult(null);
                final Context callerCtx = (param.thisObject instanceof Context)
                        ? (Context) param.thisObject : getAppContext();
                redirectClientHubIntent(callerCtx, intent);
            }
        };

        try {
            Class<?> ctxImpl = Class.forName("android.app.ContextImpl");
            XposedHelpers.findAndHookMethod(ctxImpl, "startActivity", Intent.class, Bundle.class, redirectHook);
            logI("Hooked ContextImpl.startActivity(Intent, Bundle) for ClientHubActivity redirect");
        } catch (Throwable t) {
            logW("Failed hooking ContextImpl.startActivity(Intent, Bundle): " + t.getMessage());
        }

        try {
            XposedHelpers.findAndHookMethod(ContextWrapper.class, "startActivity", Intent.class, redirectHook);
            logI("Hooked ContextWrapper.startActivity(Intent) for ClientHubActivity redirect");
        } catch (Throwable t) {
            logW("Failed hooking ContextWrapper.startActivity(Intent): " + t.getMessage());
        }
    }

    private static void redirectClientHubIntent(final Context fallbackCtx, Intent hubIntent) {
        try {
            String targetJson = hubIntent.getStringExtra("target_json");
            String requestJson = hubIntent.getStringExtra("start_request_json");
            if (TextUtils.isEmpty(targetJson) || TextUtils.isEmpty(requestJson)) {
                logW("ClientHubActivity redirect aborted: missing target_json or start_request_json");
                return;
            }
            JSONObject jo = new JSONObject(targetJson);
            String targetPkg = jo.getString("target_package_name");
            String targetAct = jo.getString("target_activity_name");
            if (TextUtils.isEmpty(targetPkg) || TextUtils.isEmpty(targetAct)) {
                logW("ClientHubActivity redirect aborted: empty target component");
                return;
            }

            final Intent directIntent = new Intent();
            directIntent.setPackage(targetPkg);
            directIntent.setClassName(targetPkg, targetAct);
            directIntent.putExtra("start_request_json", requestJson);

            logI("Redirecting ClientHubActivity -> " + targetPkg + "/" + targetAct);
            Runnable launchTask = new Runnable() {
                @Override
                public void run() {
                    REDIRECT_GUARD.set(Boolean.TRUE);
                    try {
                        Activity top = findTopActivity();
                        if (top != null) {
                            top.startActivityForResult(directIntent, REQ_CODE_CLIENT_HUB);
                            logI("Launched JumpActivity via startActivityForResult on " + top.getClass().getName());
                        } else if (fallbackCtx != null) {
                            directIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            fallbackCtx.startActivity(directIntent);
                            logW("No top Activity found; launched JumpActivity with NEW_TASK (getCallingPackage will be null)");
                        } else {
                            logW("ClientHubActivity redirect failed: no Activity or Context available");
                        }
                    } catch (Throwable t) {
                        logE("Failed launching redirected JumpActivity", t);
                    } finally {
                        REDIRECT_GUARD.set(Boolean.FALSE);
                    }
                }
            };
            Handler h = getMainHandler();
            if (h != null) {
                h.post(launchTask);
            } else {
                launchTask.run();
            }
        } catch (Throwable t) {
            logE("Error parsing ClientHubActivity intent", t);
        }
    }

    private static void installDeviceFactoryHook(final ClassLoader hostCl) {
        Class<?> factoryCls = XposedHelpers.findClassIfExists(CLS_DEVICE_FACTORY, hostCl);
        Class<?> bizCfgCls = XposedHelpers.findClassIfExists(CLS_BIZ_DEVICE_CONFIG, hostCl);
        Class<?> baseDevCls = XposedHelpers.findClassIfExists(CLS_BASE_DEVICE, hostCl);
        if (factoryCls == null || bizCfgCls == null || baseDevCls == null) {
            logW("Amap wearable classes missing: factory=" + factoryCls
                    + " bizCfg=" + bizCfgCls + " baseDev=" + baseDevCls);
            return;
        }

        Method targetMethod = null;
        for (Method m : factoryCls.getDeclaredMethods()) {
            int mod = m.getModifiers();
            if (!Modifier.isStatic(mod)) {
                continue;
            }
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 1 && pt[0] == bizCfgCls && m.getReturnType() == baseDevCls) {
                targetMethod = m;
                break;
            }
        }
        if (targetMethod == null) {
            logW("DeviceFactory static (BizDeviceConfig) -> BaseDevice method not found");
            return;
        }

        final Class<?> deviceInfoCls = XposedHelpers.findClassIfExists(CLS_DEVICE_INFO, hostCl);
        final Class<?> fBizCfgCls = bizCfgCls;

        XposedBridge.hookMethod(targetMethod, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.getResult() != null || param.args == null || param.args.length != 1) {
                    return;
                }
                Object bizConfig = param.args[0];
                if (bizConfig == null) {
                    return;
                }
                String configId;
                try {
                    Field fA = fBizCfgCls.getDeclaredField("a");
                    fA.setAccessible(true);
                    configId = (String) fA.get(bizConfig);
                } catch (Throwable t) {
                    logW("Failed reading BizDeviceConfig.a: " + t.getMessage());
                    return;
                }

                String peerPkg;
                String peerFp;
                boolean isLatest;
                if (CONFIG_HUAWEI_WATCH.equals(configId)) {
                    peerPkg = PEER_PKG_GT;
                    peerFp = PEER_FP_GT;
                    isLatest = false;
                } else if (CONFIG_HUAWEI_WATCH_LATEST.equals(configId)) {
                    peerPkg = PEER_PKG_LATEST;
                    peerFp = PEER_FP_LATEST;
                    isLatest = true;
                } else {
                    return;
                }

                try {
                    Object bridge = createBridgeDevice(hostCl, deviceInfoCls, fBizCfgCls,
                            configId, bizConfig, peerPkg, peerFp, isLatest);
                    if (bridge != null) {
                        param.setResult(bridge);
                        logI("Injected HuaweiWatchBridgeDevice for " + configId + " -> " + peerPkg);
                    }
                } catch (Throwable t) {
                    logE("Failed creating HuaweiWatchBridgeDevice for " + configId, t);
                }
            }
        });
        logI("Hooked DeviceFactory." + targetMethod.getName() + "(BizDeviceConfig) -> BaseDevice");
    }

    private static synchronized void ensureBridgeLoaded(
            ClassLoader hostCl, Class<?> deviceInfoCls, Class<?> bizCfgCls) throws Exception {
        if (sBridgeCtor != null && sDeviceInfoCtor != null) {
            return;
        }
        byte[] dexBytes = readBridgeDexBytes();
        if (dexBytes == null || dexBytes.length == 0) {
            throw new IllegalStateException("Unable to load " + BRIDGE_ASSET + " from module");
        }
        logI("Loaded " + BRIDGE_ASSET + " (" + dexBytes.length + " bytes)");
        ClassLoader bridgeCl = new InMemoryDexClassLoader(ByteBuffer.wrap(dexBytes), hostCl);
        Class<?> bridgeCls = bridgeCl.loadClass(BRIDGE_DEVICE_CLS);
        Constructor<?> bridgeCtor = bridgeCls.getConstructor(
                deviceInfoCls, Context.class, String.class, String.class, boolean.class);
        Constructor<?> infoCtor = deviceInfoCls.getConstructor(
                String.class, String.class, bizCfgCls);
        sBridgeClassLoader = bridgeCl;
        sBridgeCtor = bridgeCtor;
        sDeviceInfoCtor = infoCtor;
        logI("Initialized InMemoryDexClassLoader for " + BRIDGE_DEVICE_CLS);
    }

    private static Object createBridgeDevice(
            ClassLoader hostCl,
            Class<?> deviceInfoCls,
            Class<?> bizCfgCls,
            String configId,
            Object bizConfig,
            String peerPkg,
            String peerFp,
            boolean isLatest) throws Exception {
        Context appCtx = getAppContext();
        if (appCtx == null) {
            logW("Application context not ready yet for " + configId);
            return null;
        }
        if (deviceInfoCls == null) {
            logW("DeviceInfo class not found");
            return null;
        }
        ensureBridgeLoaded(hostCl, deviceInfoCls, bizCfgCls);
        Object deviceInfo = sDeviceInfoCtor.newInstance(configId, "HUAWEI", bizConfig);
        return sBridgeCtor.newInstance(deviceInfo, appCtx, peerPkg, peerFp, isLatest);
    }

    private static byte[] readBridgeDexBytes() {
        // Primary: ClassLoader resource stream
        try (InputStream is = AmapWearBridgeEntry.class.getClassLoader()
                .getResourceAsStream(BRIDGE_ASSET)) {
            if (is != null) {
                return readAllBytes(is);
            }
        } catch (Throwable t) {
            logW("getResourceAsStream failed for " + BRIDGE_ASSET + ": " + t.getMessage());
        }
        // Fallback: ZipFile via initZygote modulePath
        String mp = sModulePath;
        if (!TextUtils.isEmpty(mp)) {
            try (ZipFile zf = new ZipFile(mp)) {
                ZipEntry entry = zf.getEntry(BRIDGE_ASSET);
                if (entry != null) {
                    try (InputStream is = zf.getInputStream(entry)) {
                        return readAllBytes(is);
                    }
                }
            } catch (Throwable t) {
                logW("ZipFile fallback failed for " + mp + ": " + t.getMessage());
            }
        }
        return null;
    }

    private static byte[] readAllBytes(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) != -1) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
