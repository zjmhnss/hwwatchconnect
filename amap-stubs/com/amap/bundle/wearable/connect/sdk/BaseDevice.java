package com.amap.bundle.wearable.connect.sdk;

import com.amap.bundle.wearable.connect.config.BizDeviceConfig;
import com.amap.bundle.wearable.connect.model.DeviceInfo;
import com.amap.bundle.wearable.connect.sdk.inter.IDevice;
import com.amap.bundle.wearable.connect.sdk.inter.IDeviceConnectCallback;
import com.amap.bundle.wearable.utils.DeviceConnectCallbackHelper;
import java.util.Map;

public abstract class BaseDevice implements IDevice {
    public final DeviceInfo a;
    public final DeviceConnectCallbackHelper b;

    public BaseDevice(DeviceInfo info) {
        this.a = info;
        this.b = new DeviceConnectCallbackHelper();
    }

    @Override
    public final void addConnectCallback(IDeviceConnectCallback callback) {
        throw new UnsupportedOperationException("stub");
    }

    @Override
    public final DeviceInfo getDeviceInfo() {
        return a;
    }

    @Override
    public String getDisplayName() {
        return "";
    }

    @Override
    public Map getExtraMap() {
        return null;
    }

    @Override
    public void isSupport(BizDeviceConfig config, Callback callback) {
        if (callback != null) {
            callback.onCallback(true);
        }
    }

    @Override
    public void onReceiveBizBeginData(String data) {
    }

    @Override
    public final void removeConnectCallback(IDeviceConnectCallback callback) {
        throw new UnsupportedOperationException("stub");
    }
}
