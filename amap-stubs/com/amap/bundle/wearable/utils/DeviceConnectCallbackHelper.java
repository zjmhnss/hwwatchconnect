package com.amap.bundle.wearable.utils;

import com.amap.bundle.wearable.connect.sdk.inter.IDevice;
import com.amap.bundle.wearable.connect.sdk.inter.IDeviceConnectCallback;
import java.util.LinkedList;
import org.json.JSONObject;

public class DeviceConnectCallbackHelper implements IDeviceConnectCallback {
    public final LinkedList a = new LinkedList();

    @Override
    public final void onConnect(IDevice device, int code, String msg) {
        throw new UnsupportedOperationException("stub");
    }

    @Override
    public final void onDisconnect(IDevice device, int code, String msg) {
        throw new UnsupportedOperationException("stub");
    }

    @Override
    public final void onReceive(IDevice device, JSONObject data) {
        throw new UnsupportedOperationException("stub");
    }
}
