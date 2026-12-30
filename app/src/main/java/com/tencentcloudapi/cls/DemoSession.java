package com.tencentcloudapi.cls;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.text.format.DateFormat;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.tencentcloudapi.cls.android.BuildConfig;
import com.tencentcloudapi.cls.android.ClsConfigOptions;
import com.tencentcloudapi.cls.android.ClsDataAPI;
import com.tencentcloudapi.cls.android.Credential;
import com.tencentcloudapi.cls.android.TrackLogEventCallBack;
import com.tencentcloudapi.cls.android.exceptions.InvalidDataException;
import com.tencentcloudapi.cls.android.producer.common.LogItem;
import com.tencentcloudapi.cls.plugin.network_diagnosis.CLSNetworkDiagnosis;
import com.tencentcloudapi.cls.plugin.network_diagnosis.INetworkDiagnosis;
import com.tencentcloudapi.cls.plugin.network_diagnosis.NetworkDiagnosisPlugin;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Deque;

/** Matches the SDK's process lifetime; callbacks never retain an Activity. */
final class DemoSession {
    static final DemoSession INSTANCE = new DemoSession();
    static final String HOST = "ap-guangzhou-open.cls.tencentcs.com";
    static final String ENDPOINT = "https://" + HOST;
    private static final long PROBE_TIMEOUT_MS = 45_000L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Deque<String> entries = new ArrayDeque<>();
    private final MutableLiveData<String> messages = new MutableLiveData<>("");
    final LiveData<String> history = messages;
    private Context app;
    private ClsDataAPI client;
    private boolean pluginReady;
    private Runnable probeTimeout;

    private DemoSession() { }

    boolean isReady() { return client != null; }
    boolean canProbe() { return pluginReady && probeTimeout == null; }
    String topic() { return client.getClsConfigOptions().getTopicId(); }
    String uin() { return client.getClsConfigOptions().getCredential().getUin(); }

    void initialize(Context context, String topic, String uin) {
        if (isReady()) return;
        app = context.getApplicationContext();
        try {
            ClsConfigOptions config = new ClsConfigOptions(ENDPOINT, topic, Credential.withUin(uin));
            config.addTag("cls_android", BuildConfig.SDK_VERSION);
            config.setCallback((status, ignored) -> main.post(() -> record(app.getString(
                    Integer.valueOf(TrackLogEventCallBack.SUCCESS).equals(status)
                            ? R.string.upload_ok : R.string.upload_failed))));
            ClsDataAPI.startWithConfigOptions(app, config);
            client = ClsDataAPI.sharedInstance(app);
        } catch (RuntimeException e) {
            record(app.getString(R.string.init_failed));
            return;
        }
        try {
            NetworkDiagnosisPlugin plugin = new NetworkDiagnosisPlugin();
            plugin.addCustomField("source", "android_demo");
            client.addPlugin(plugin).startPlugin(app);
            pluginReady = true;
        } catch (RuntimeException | LinkageError e) {
            record(app.getString(R.string.plugin_failed));
        }
        record(app.getString(R.string.initialized));
    }

    void sendLog() {
        if (!isReady()) return;
        try {
            LogItem item = new LogItem();
            item.PushBack("source", "android_demo");
            item.PushBack("message", "hello from CLS Android SDK");
            client.trackLog(item);
            record(app.getString(R.string.log_submitted));
            client.flush();
        } catch (InvalidDataException | RuntimeException e) {
            record(app.getString(R.string.log_failed));
        }
    }

    void runProbe(int selection, String label, ProbeTarget target) {
        if (!canProbe()) return;
        Runnable timeout = () -> {
            probeTimeout = null;
            record(app.getString(R.string.probe_timeout, label));
        };
        probeTimeout = timeout;
        main.postDelayed(timeout, PROBE_TIMEOUT_MS);
        record(app.getString(R.string.probe_started, label));
        INetworkDiagnosis.Callback callback = response -> main.post(() -> {
            if (probeTimeout == timeout) finishProbe(describe(label, response));
        });
        try {
            dispatchProbe(CLSNetworkDiagnosis.getInstance(), selection, target, callback);
        } catch (RuntimeException | LinkageError e) {
            finishProbe(app.getString(R.string.probe_failed, label));
        }
    }

    static void dispatchProbe(INetworkDiagnosis diagnosis, int selection, ProbeTarget target,
                              INetworkDiagnosis.Callback callback) {
        switch (selection) {
            case ProbeTarget.HTTP:
                INetworkDiagnosis.HttpRequest http = request(new INetworkDiagnosis.HttpRequest(), target);
                http.headerOnly = true;
                http.downloadBytesLimit = 1024;
                diagnosis.http(http, callback);
                break;
            case 1:
                diagnosis.dns(request(new INetworkDiagnosis.DnsRequest(), target), callback);
                break;
            case 2:
                diagnosis.ping(request(new INetworkDiagnosis.PingRequest(), target), callback);
                break;
            case 3:
                INetworkDiagnosis.MtrRequest mtr = request(new INetworkDiagnosis.MtrRequest(), target);
                mtr.protocol = INetworkDiagnosis.MtrRequest.Protocol.ICMP;
                mtr.maxTTL = 12;
                diagnosis.mtr(mtr, callback);
                break;
            case ProbeTarget.TCP:
                INetworkDiagnosis.TcpPingRequest tcp = request(new INetworkDiagnosis.TcpPingRequest(), target);
                tcp.port = target.port;
                diagnosis.tcpPing(tcp, callback);
                break;
            default:
                throw new IllegalArgumentException("Unknown probe type");
        }
    }

    private static <T extends INetworkDiagnosis.PingRequest> T request(T request, ProbeTarget target) {
        request.domain = target.address;
        request.multiplePortsDetect = false;
        request.maxTimes = 1;
        request.timeout = 3000;
        return request;
    }

    private String describe(String label, INetworkDiagnosis.Response response) {
        String failed = app.getString(R.string.probe_failed, label);
        if (response == null || !TextUtils.isEmpty(response.error) || response.content == null) return failed;
        try {
            JSONObject data = new JSONObject(response.content);
            int error = data.optInt("errCode", 0);
            if (error != 0) return failed + " · " + app.getString(R.string.probe_error_code, error);
            String result = app.getString(R.string.probe_completed, label);
            int http = data.optInt("httpCode", 0);
            if (http >= 100 && http <= 599) result += " · " + app.getString(R.string.probe_http_code, http);
            long elapsed = data.optLong("requestTime", -1);
            if (elapsed >= 0) result += " · " + app.getString(R.string.probe_duration, elapsed);
            return result;
        } catch (JSONException e) {
            return failed;
        }
    }

    private void finishProbe(String result) {
        main.removeCallbacks(probeTimeout);
        probeTimeout = null;
        record(result);
    }

    private void record(String message) {
        if (entries.size() == 20) entries.removeLast();
        entries.addFirst(DateFormat.format("HH:mm:ss", System.currentTimeMillis()) + "  " + message);
        messages.setValue(TextUtils.join("\n", entries));
    }
}
