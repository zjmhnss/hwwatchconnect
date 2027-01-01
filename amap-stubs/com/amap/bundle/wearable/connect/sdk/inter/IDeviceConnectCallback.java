package com.amap.bundle.wearable.connect.sdk.inter;

import org.json.JSONObject;

public interface IDeviceConnectCallback {
    void onConnect(IDevice device, int code, String msg);

    void onDisconnect(IDevice device, int code, String msg);

    void onReceive(IDevice device, JSONObject data);
}
