package io.github.gt4voicebridge;

import android.content.Context;
import android.content.Intent;
import android.util.Log;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class VoiceBridgeEntry implements IXposedHookLoadPackage, IXposedHookZygoteInit {
    private static final String TAG = "GT4VoiceBridge";
    private static final String TARGET_PKG = "com.huawei.health";
    private static final String MODE_PROP = "debug.gt4voice.mode";
    private static final String MODE_EMUI = "emui";
    private static final String MODE_HARMONY = "harmony";

    private static final String CLS_COMMON_UTIL = "health.compact.a.CommonUtil";
    private static final String CLS_PARSER_IFACE = "com.huawei.hwdevice.phoneprocess.binder.ParserInterface";
    private static final String CLS_SCO_UTILS = "com.huawei.hwdevice.phoneprocess.mgr.hwvoicekitmgr.ScoUtils";
    private static final String CLS_DEVICE_INFO = "com.huawei.health.devicemgr.business.entity.DeviceInfo";
    private static final String CLS_PROPERTY_UTIL = "com.huawei.hiassistant.platform.base.util.PropertyUtil";

    private static final class Profile {
        final String name;
        final String[] commonUtilMethods;
        final String hexUtilsClass;
        final String hexStrMethod;
        final String hexByteMethod;
        final String handsetInfoClass;
        final String handsetParseMethod;
        final String handsetBuildMethod;
        final String phoneInfoClass;
        final String phoneCalcSizeMethod;
        final String setterBrand;
        final String setterManufacturer;
        final String setterEmuiSdk;
        final String setterIsHarmony;
        final String setterHarmonyApi;
        final String setterHarmonyVer;
        final String voiceKitMgrClass;
        final String[] authMethods;
        final String actionMethod;
        final String voiceSenderClass;
        final String voiceSenderMethod;

        Profile(
                String name,
                String[] commonUtilMethods,
                String hexUtilsClass,
                String hexStrMethod,
                String hexByteMethod,
                String handsetInfoClass,
                String handsetParseMethod,
                String handsetBuildMethod,
                String phoneInfoClass,
                String phoneCalcSizeMethod,
                String setterBrand,
                String setterManufacturer,
                String setterEmuiSdk,
                String setterIsHarmony,
                String setterHarmonyApi,
                String setterHarmonyVer,
                String voiceKitMgrClass,
                String[] authMethods,
                String actionMethod,
                String voiceSenderClass,
                String voiceSenderMethod) {
            this.name = name;
            this.commonUtilMethods = commonUtilMethods;
            this.hexUtilsClass = hexUtilsClass;
            this.hexStrMethod = hexStrMethod;
            this.hexByteMethod = hexByteMethod;
            this.handsetInfoClass = handsetInfoClass;
            this.handsetParseMethod = handsetParseMethod;
            this.handsetBuildMethod = handsetBuildMethod;
            this.phoneInfoClass = phoneInfoClass;
            this.phoneCalcSizeMethod = phoneCalcSizeMethod;
            this.setterBrand = setterBrand;
            this.setterManufacturer = setterManufacturer;
            this.setterEmuiSdk = setterEmuiSdk;
            this.setterIsHarmony = setterIsHarmony;
            this.setterHarmonyApi = setterHarmonyApi;
            this.setterHarmonyVer = setterHarmonyVer;
            this.voiceKitMgrClass = voiceKitMgrClass;
            this.authMethods = authMethods;
            this.actionMethod = actionMethod;
            this.voiceSenderClass = voiceSenderClass;
            this.voiceSenderMethod = voiceSenderMethod;
        }
    }

    // Verified against com.huawei.health 17.0.11.310 (1700011310) bytecode:
    // - CommonUtil.bg() is EmuiBuild.c || HarmonyBuild.d (gates HMS silentSignIn in oag.u()), so do NOT hook bg().
    // - CommonUtil.bd() is SystemInfo.f() (gates oag.a(int) and oec.b(List, DeviceInfo)).
    // - CommonUtil.bf() is bd() || bg() (gates oag.y()).
    private static final Profile PROFILE_310 = new Profile(
            "17.0.11.310",
            new String[] {"bd", "bf"},
            "esb", "e", "d",
            "oec", "c", "b",
            "oef", "c", "e", "m", "i", "l", "k", "n",
            "oag", new String[] {"e", "a"}, "a",
            "oaf", "b");

    // Original profile for com.huawei.health 17.0.11.300:
    // - Strictly do NOT hook bf() so LoginInit + ThirdPartyProxy + STREAM_VOICE_CALL path stays active.
    private static final Profile PROFILE_300 = new Profile(
            "17.0.11.300",
            new String[] {"be", "bg"},
            "esa", "b", "d",
            "oed", "b", "c",
            "oee", "c", "d", "k", "f", "m", "o", "n",
            "oaj", new String[] {"b"}, "a",
            "oag", "c");

    private static final Profile[] PROFILES = new Profile[] {PROFILE_310, PROFILE_300};

    private static final ThreadLocal<Integer> VOICE_SCOPE = new ThreadLocal<Integer>() {
        @Override
        protected Integer initialValue() {
            return 0;
        }
    };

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

    @Override
    public void initZygote(StartupParam startupParam) throws Throwable {
        if (startupParam != null) {
            AmapWearBridgeEntry.setModulePath(startupParam.modulePath);
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null) {
            return;
        }
        if (AmapWearBridgeEntry.TARGET_PKG.equals(lpparam.packageName)) {
            AmapWearBridgeEntry.handleLoadPackage(lpparam);
            return;
        }
        if (!TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        String process = lpparam.processName;
        ClassLoader cl = lpparam.classLoader;
        logI("Loaded in process: " + process);

        try {
            installHooks(cl, process);
        } catch (Throwable t) {
            logE("Fatal error installing hooks in process " + process, t);
        }
    }

    private Profile detectProfile(ClassLoader cl) {
        for (Profile p : PROFILES) {
            if (isVoiceKitMgrMatch(findClassQuietly(p.voiceKitMgrClass, cl), cl, false)) {
                return p;
            }
        }
        for (Profile p : PROFILES) {
            if (isHandsetInfoMatch(findClassQuietly(p.handsetInfoClass, cl), cl, p, false)
                    && isPhoneInfoMatch(findClassQuietly(p.phoneInfoClass, cl), p, false)) {
                return p;
            }
        }
        return null;
    }

    private void installHooks(ClassLoader cl, String process) {
        Profile profile = detectProfile(cl);
        if (profile == null) {
            logW("No matching Huawei Health profile detected in " + process
                    + " (tried 17.0.11.310 and 17.0.11.300)");
            return;
        }
        logI("Detected Huawei Health profile: " + profile.name + " in " + process);

        Class<?> commonUtil = findClassQuietly(CLS_COMMON_UTIL, cl);
        Class<?> hexUtils = verifyHexUtils(findClassQuietly(profile.hexUtilsClass, cl), profile);
        Class<?> handsetInfo = verifyHandsetInfo(findClassQuietly(profile.handsetInfoClass, cl), cl, profile);
        Class<?> phoneInfo = verifyPhoneInfo(findClassQuietly(profile.phoneInfoClass, cl), profile);
        Class<?> voiceKitMgr = verifyVoiceKitMgr(findClassQuietly(profile.voiceKitMgrClass, cl), cl);
        Class<?> voiceSender = findClassQuietly(profile.voiceSenderClass, cl);

        if (commonUtil == null) {
            logW("CommonUtil not found; scoped hook skipped in " + process);
        } else {
            hookScopedCommonUtil(commonUtil, profile);
        }

        if (handsetInfo == null) {
            logW("HandsetInfo (" + profile.handsetInfoClass + ") not found in " + process);
        } else {
            int count = hookScopeGuardOnDeclaredMethods(handsetInfo, "HandsetInfo");
            logI("Installed scope guard on HandsetInfo (" + handsetInfo.getName() + "): " + count + " methods");
        }

        if (voiceKitMgr == null) {
            logW("HwVoiceKitManager (" + profile.voiceKitMgrClass + ") not found in " + process);
        } else {
            int count = hookScopeGuardOnDeclaredMethods(voiceKitMgr, "HwVoiceKitManager");
            logI("Installed scope guard on HwVoiceKitManager (" + voiceKitMgr.getName() + "): " + count + " methods");
            hookVoiceKitDiagnostics(voiceKitMgr, cl, profile);
            hookHiAiEngineProxy(voiceKitMgr, cl);
        }

        if (phoneInfo == null) {
            logW("PhoneInfo (" + profile.phoneInfoClass + ") not found in " + process);
        } else {
            hookPhoneInfoSerialization(phoneInfo, hexUtils, profile);
        }

        if (voiceSender != null) {
            hookVoiceSenderDiagnostics(voiceSender, profile);
        } else {
            logW("VoiceSender (" + profile.voiceSenderClass + ") not found in " + process);
        }

        logI("Hook setup completed for profile " + profile.name + " in process: " + process);
    }

    private Class<?> findClassQuietly(String name, ClassLoader cl) {
        try {
            return XposedHelpers.findClassIfExists(name, cl);
        } catch (Throwable t) {
            logW("findClassIfExists failed for " + name + ": " + t.getMessage());
            return null;
        }
    }

    private Class<?> verifyHexUtils(Class<?> cls, Profile p) {
        if (cls == null) {
            return null;
        }
        try {
            Method strMethod = cls.getDeclaredMethod(p.hexStrMethod, String.class);
            Method byteMethod = cls.getDeclaredMethod(p.hexByteMethod, int.class);
            if (Modifier.isStatic(strMethod.getModifiers()) && strMethod.getReturnType() == String.class
                    && Modifier.isStatic(byteMethod.getModifiers()) && byteMethod.getReturnType() == String.class) {
                logI("Verified HexUtils: " + cls.getName() + " (" + p.hexStrMethod + ", " + p.hexByteMethod + ")");
                return cls;
            }
        } catch (Throwable t) {
            logW("HexUtils signature mismatch on " + cls.getName() + ": " + t.getMessage());
        }
        return null;
    }

    private boolean isHandsetInfoMatch(Class<?> cls, ClassLoader cl, Profile p, boolean logFailure) {
        if (cls == null) {
            return false;
        }
        try {
            Class<?> devInfo = findClassQuietly(CLS_DEVICE_INFO, cl);
            if (devInfo == null) {
                return false;
            }
            cls.getDeclaredMethod(p.handsetParseMethod, byte[].class, devInfo);
            cls.getDeclaredMethod(p.handsetBuildMethod, List.class, devInfo);
            return true;
        } catch (Throwable t) {
            if (logFailure) {
                logW("HandsetInfo signature mismatch on " + cls.getName() + ": " + t.getMessage());
            }
            return false;
        }
    }

    private Class<?> verifyHandsetInfo(Class<?> cls, ClassLoader cl, Profile p) {
        if (isHandsetInfoMatch(cls, cl, p, true)) {
            logI("Verified HandsetInfo: " + cls.getName());
            return cls;
        }
        return null;
    }

    private boolean isPhoneInfoMatch(Class<?> cls, Profile p, boolean logFailure) {
        if (cls == null) {
            return false;
        }
        try {
            Method c = cls.getDeclaredMethod(p.phoneCalcSizeMethod, List.class);
            if (c.getReturnType() != int.class) {
                return false;
            }
            String[] setters = {
                p.setterBrand,
                p.setterManufacturer,
                p.setterEmuiSdk,
                p.setterIsHarmony,
                p.setterHarmonyApi,
                p.setterHarmonyVer
            };
            for (String s : setters) {
                Method m = cls.getDeclaredMethod(s, String.class);
                if (m.getReturnType() != void.class) {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            if (logFailure) {
                logW("PhoneInfo signature mismatch on " + cls.getName() + ": " + t.getMessage());
            }
            return false;
        }
    }

    private Class<?> verifyPhoneInfo(Class<?> cls, Profile p) {
        if (isPhoneInfoMatch(cls, p, true)) {
            logI("Verified PhoneInfo: " + cls.getName());
            return cls;
        }
        return null;
    }

    private boolean isVoiceKitMgrMatch(Class<?> cls, ClassLoader cl, boolean logFailure) {
        if (cls == null) {
            return false;
        }
        try {
            Class<?> parserIface = findClassQuietly(CLS_PARSER_IFACE, cl);
            Class<?> scoUtils = findClassQuietly(CLS_SCO_UTILS, cl);
            if (parserIface == null || !parserIface.isAssignableFrom(cls)) {
                if (logFailure) {
                    logW("HwVoiceKitManager does not implement ParserInterface: " + cls.getName());
                }
                return false;
            }
            if (scoUtils != null) {
                boolean hasScoField = false;
                for (Field f : cls.getDeclaredFields()) {
                    if (f.getType() == scoUtils) {
                        hasScoField = true;
                        break;
                    }
                }
                if (!hasScoField) {
                    if (logFailure) {
                        logW("HwVoiceKitManager missing ScoUtils field: " + cls.getName());
                    }
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            if (logFailure) {
                logW("HwVoiceKitManager verification failed on " + cls.getName() + ": " + t.getMessage());
            }
            return false;
        }
    }

    private Class<?> verifyVoiceKitMgr(Class<?> cls, ClassLoader cl) {
        if (isVoiceKitMgrMatch(cls, cl, true)) {
            logI("Verified HwVoiceKitManager: " + cls.getName());
            return cls;
        }
        return null;
    }

    private void hookScopedCommonUtil(Class<?> commonUtil, Profile profile) {
        for (final String name : profile.commonUtilMethods) {
            try {
                Method m = commonUtil.getDeclaredMethod(name);
                if (!Modifier.isStatic(m.getModifiers()) || m.getReturnType() != boolean.class) {
                    logW("CommonUtil." + name + "() unexpected signature");
                    continue;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Integer depth = VOICE_SCOPE.get();
                        if (depth != null && depth > 0) {
                            param.setResult(Boolean.TRUE);
                        }
                    }
                });
                logI("Hooked scoped CommonUtil." + name + "()");
            } catch (Throwable t) {
                logE("Failed to hook CommonUtil." + name + "()", t);
            }
        }
    }

    private int hookScopeGuardOnDeclaredMethods(Class<?> target, final String label) {
        int hooked = 0;
        final XC_MethodHook guard = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Integer depth = VOICE_SCOPE.get();
                VOICE_SCOPE.set((depth == null ? 0 : depth) + 1);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Integer depth = VOICE_SCOPE.get();
                int next = (depth == null ? 0 : depth) - 1;
                if (next <= 0) {
                    VOICE_SCOPE.set(0);
                } else {
                    VOICE_SCOPE.set(next);
                }
            }
        };

        Method[] declared;
        try {
            declared = target.getDeclaredMethods();
        } catch (Throwable t) {
            logE("Failed listing declared methods of " + label, t);
            return 0;
        }
        for (Method m : declared) {
            int mod = m.getModifiers();
            if (Modifier.isAbstract(mod) || Modifier.isNative(mod) || m.isBridge() || m.isSynthetic()) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, guard);
                hooked++;
            } catch (Throwable t) {
                logW("Failed hooking " + label + "." + m.getName() + ": " + t.getMessage());
            }
        }
        return hooked;
    }

    private void hookPhoneInfoSerialization(final Class<?> phoneInfo, final Class<?> hexUtils, final Profile p) {
        try {
            final Method mBrand = phoneInfo.getDeclaredMethod(p.setterBrand, String.class);
            final Method mManufacturer = phoneInfo.getDeclaredMethod(p.setterManufacturer, String.class);
            final Method mEmuiSdk = phoneInfo.getDeclaredMethod(p.setterEmuiSdk, String.class);
            final Method mIsHarmony = phoneInfo.getDeclaredMethod(p.setterIsHarmony, String.class);
            final Method mHarmonyApi = phoneInfo.getDeclaredMethod(p.setterHarmonyApi, String.class);
            final Method mHarmonyVer = phoneInfo.getDeclaredMethod(p.setterHarmonyVer, String.class);
            final Method mCalcSize = phoneInfo.getDeclaredMethod(p.phoneCalcSizeMethod, List.class);

            final Method mHexStr = hexUtils != null ? hexUtils.getDeclaredMethod(p.hexStrMethod, String.class) : null;
            final Method mHexByte = hexUtils != null ? hexUtils.getDeclaredMethod(p.hexByteMethod, int.class) : null;

            XposedBridge.hookMethod(mCalcSize, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object self = param.thisObject;
                        if (self == null) {
                            return;
                        }
                        String mode = readMode();
                        String huaweiHex = encodeStringHex(mHexStr, "HUAWEI");
                        mBrand.invoke(self, huaweiHex);
                        mManufacturer.invoke(self, huaweiHex);

                        if (MODE_HARMONY.equalsIgnoreCase(mode)) {
                            String emui29Hex = encodeIntByteHex(mHexByte, 29);
                            mEmuiSdk.invoke(self, emui29Hex);
                            mIsHarmony.invoke(self, encodeIntByteHex(mHexByte, 1));
                            mHarmonyApi.invoke(self, encodeIntByteHex(mHexByte, 8));
                            mHarmonyVer.invoke(self, encodeStringHex(mHexStr, "3.0.0"));
                            logI("Patched HandsetInfo (1.16) -> BRAND=HUAWEI, MANUFACTURER=HUAWEI, EMUI_SDK=29, HARMONY=3.0.0(api=8), mode=harmony");
                        } else {
                            String emui26Hex = encodeIntByteHex(mHexByte, 26);
                            mEmuiSdk.invoke(self, emui26Hex);
                            logI("Patched HandsetInfo (1.16) -> BRAND=HUAWEI, MANUFACTURER=HUAWEI, EMUI_SDK=26, mode=" + mode);
                        }
                    } catch (Throwable t) {
                        logE("Error patching PhoneInfo before " + p.phoneCalcSizeMethod + "(List)", t);
                    }
                }
            });
            logI("Hooked PhoneInfo (" + phoneInfo.getName() + "." + p.phoneCalcSizeMethod + ") for HandsetInfo (1.16) patching");
        } catch (Throwable t) {
            logE("Failed to hook PhoneInfo." + p.phoneCalcSizeMethod + "(List)", t);
        }
    }

    private void hookVoiceKitDiagnostics(Class<?> voiceKitMgr, ClassLoader cl, final Profile p) {
        try {
            Class<?> devInfo = findClassQuietly(CLS_DEVICE_INFO, cl);
            if (devInfo != null) {
                Method getResult = XposedHelpers.findMethodExactIfExists(voiceKitMgr, "getResult", devInfo, byte[].class);
                if (getResult != null) {
                    XposedBridge.hookMethod(getResult, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                byte[] data = (byte[]) param.args[1];
                                if (data != null && data.length >= 2) {
                                    int sid = data[0] & 0xFF;
                                    int cid = data[1] & 0xFF;
                                    if (cid != 2) {
                                        logI("VoiceKit RX sid=" + sid + " cid=" + cid + " len=" + data.length);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    logI("Hooked HwVoiceKitManager.getResult diagnostics");
                }
            }
        } catch (Throwable t) {
            logW("Failed to hook HwVoiceKitManager.getResult: " + t.getMessage());
        }

        for (final String authName : p.authMethods) {
            try {
                Method authMethod = XposedHelpers.findMethodExactIfExists(voiceKitMgr, authName, String.class, String.class);
                if (authMethod != null && authMethod.getReturnType() == void.class) {
                    XposedBridge.hookMethod(authMethod, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            String uid = (String) param.args[0];
                            String token = (String) param.args[1];
                            boolean hasUid = uid != null && !uid.isEmpty();
                            int tokenLen = token == null ? 0 : token.length();
                            logI("VoiceKit HuaweiAT update (" + authName + ") -> hasUid=" + hasUid + ", tokenLen=" + tokenLen);
                        }
                    });
                    logI("Hooked HwVoiceKitManager." + authName + "(uid, token) diagnostics");
                }
            } catch (Throwable t) {
                logW("Failed to hook HwVoiceKitManager." + authName + "(String,String): " + t.getMessage());
            }
        }

        try {
            Method actionMethod = XposedHelpers.findMethodExactIfExists(voiceKitMgr, p.actionMethod, int.class);
            if (actionMethod != null && actionMethod.getReturnType() == void.class) {
                XposedBridge.hookMethod(actionMethod, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        logI("VoiceKit handleVoiceKit action=" + param.args[0]);
                    }
                });
                logI("Hooked HwVoiceKitManager." + p.actionMethod + "(int) diagnostics");
            }
        } catch (Throwable t) {
            logW("Failed to hook HwVoiceKitManager." + p.actionMethod + "(int): " + t.getMessage());
        }
    }

    private void hookHiAiEngineProxy(Class<?> voiceKitMgr, ClassLoader cl) {
        Class<?> proxyType = null;
        for (Field f : voiceKitMgr.getDeclaredFields()) {
            Class<?> ft = f.getType();
            if (ft.isPrimitive() || ft.isArray() || ft.getName().startsWith("java.")
                    || ft.getName().startsWith("android.") || ft.getName().startsWith("org.json.")) {
                continue;
            }
            for (Method m : ft.getDeclaredMethods()) {
                if ("createKit".equals(m.getName())) {
                    proxyType = ft;
                    break;
                }
            }
            if (proxyType != null) {
                break;
            }
        }
        if (proxyType == null) {
            logW("HiAiEngineProxy field not found on HwVoiceKitManager");
            return;
        }
        logI("Verified HiAiEngineProxy: " + proxyType.getName());

        final XC_MethodHook propertyHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                patchPluginPropertyUtil(param.thisObject, cl);
                if (param.args != null && param.args.length >= 3) {
                    logI("HiAiEngineProxy.createKit() called lang=" + param.args[2]
                            + " hasIntent=" + (param.args[1] instanceof Intent)
                            + " hasCtx=" + (param.args[0] instanceof Context));
                } else {
                    logI("HiAiEngineProxy.createKit() called");
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                patchPluginPropertyUtil(param.thisObject, cl);
            }
        };

        int hooked = 0;
        for (Method m : proxyType.getDeclaredMethods()) {
            if ("createKit".equals(m.getName())) {
                try {
                    XposedBridge.hookMethod(m, propertyHook);
                    hooked++;
                } catch (Throwable t) {
                    logW("Failed hooking createKit on " + proxyType.getName() + ": " + t.getMessage());
                }
            }
        }
        logI("Hooked HiAiEngineProxy.createKit: " + hooked + " method(s)");
    }

    private void patchPluginPropertyUtil(Object proxyInstance, ClassLoader hostCl) {
        if (patchPropertyUtilWithLoader(hostCl, "host")) {
            return;
        }
        if (proxyInstance == null) {
            return;
        }
        Class<?> cur = proxyInstance.getClass();
        while (cur != null && cur != Object.class) {
            for (Field f : cur.getDeclaredFields()) {
                try {
                    if (f.getType().isPrimitive()) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object val = f.get(proxyInstance);
                    if (val == null) {
                        continue;
                    }
                    ClassLoader implCl = val.getClass().getClassLoader();
                    if (implCl != null && implCl != hostCl) {
                        if (patchPropertyUtilWithLoader(implCl, "plugin:" + val.getClass().getName())) {
                            return;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            cur = cur.getSuperclass();
        }
    }

    private boolean patchPropertyUtilWithLoader(ClassLoader loader, String source) {
        if (loader == null) {
            return false;
        }
        try {
            Class<?> propUtil = Class.forName(CLS_PROPERTY_UTIL, false, loader);
            setStaticStringField(propUtil, "MANUFACTURER", "HUAWEI");
            setStaticStringField(propUtil, "BRAND", "HUAWEI");
            logI("Patched PropertyUtil BRAND/MANUFACTURER=HUAWEI via " + source);
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        } catch (Throwable t) {
            logW("Failed patching PropertyUtil via " + source + ": " + t.getMessage());
            return false;
        }
    }

    private void setStaticStringField(Class<?> cls, String fieldName, String value) throws Exception {
        Field f = cls.getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(null, value);
    }

    private void hookVoiceSenderDiagnostics(Class<?> voiceSender, final Profile p) {
        try {
            Method send = XposedHelpers.findMethodExactIfExists(voiceSender, p.voiceSenderMethod, String.class, int.class);
            if (send != null && Modifier.isStatic(send.getModifiers()) && send.getReturnType() == void.class) {
                XposedBridge.hookMethod(send, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        String hex = (String) param.args[0];
                        int cid = (Integer) param.args[1];
                        logI("VoiceKit TX sid=49 cid=" + cid + " hexLen=" + (hex == null ? 0 : hex.length()));
                    }
                });
                logI("Hooked VoiceSender (" + voiceSender.getName() + "." + p.voiceSenderMethod + ") diagnostics");
            }
        } catch (Throwable t) {
            logW("Failed to hook VoiceSender." + p.voiceSenderMethod + ": " + t.getMessage());
        }
    }

    private String readMode() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object val = get.invoke(null, MODE_PROP, MODE_EMUI);
            if (val instanceof String && !((String) val).isEmpty()) {
                return (String) val;
            }
        } catch (Throwable ignored) {
        }
        String prop = System.getProperty(MODE_PROP);
        return (prop != null && !prop.isEmpty()) ? prop : MODE_EMUI;
    }

    private String encodeStringHex(Method mHexStr, String value) {
        if (mHexStr != null) {
            try {
                Object res = mHexStr.invoke(null, value);
                if (res instanceof String && !((String) res).isEmpty()) {
                    return (String) res;
                }
            } catch (Throwable ignored) {
            }
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02X", b & 0xFF));
        }
        return sb.toString();
    }

    private String encodeIntByteHex(Method mHexByte, int value) {
        if (mHexByte != null) {
            try {
                Object res = mHexByte.invoke(null, value);
                if (res instanceof String && !((String) res).isEmpty()) {
                    return (String) res;
                }
            } catch (Throwable ignored) {
            }
        }
        return String.format("%02X", value & 0xFF);
    }
}
