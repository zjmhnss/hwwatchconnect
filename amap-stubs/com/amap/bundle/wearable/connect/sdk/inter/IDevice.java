package com.amap.bundle.wearable.connect.sdk.inter;

import com.amap.bundle.wearable.connect.config.BizDeviceConfig;
import com.amap.bundle.wearable.connect.model.DeviceInfo;
import java.util.Map;

public interface IDevice {
    interface Callback {
        void onCallback(boolean supported);
    }

    void addConnectCallback(IDeviceConnectCallback callback);

    void connect();

    void disconnect();

    DeviceInfo getDeviceInfo();

    String getDeviceType();

    String getDisplayName();

    Map getExtraMap();

    boolean isConnected();

    void isSupport(BizDeviceConfig config, Callback callback);

    void onReceiveBizBeginData(String data);

    void removeConnectCallback(IDeviceConnectCallback callback);

    void send(String msg, IDeviceSendCallback callback);

    void sendNotify(String title, String content);
}
