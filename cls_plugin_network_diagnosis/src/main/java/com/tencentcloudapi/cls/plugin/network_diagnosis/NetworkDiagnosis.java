package com.tencentcloudapi.cls.plugin.network_diagnosis;

import android.content.Context;
import android.text.TextUtils;
import android.util.Pair;
import android.util.Base64;

import com.tencentcloudapi.cls.android.CLSLog;
import com.tencentcloudapi.cls.android.ClsConfigOptions;
import com.tencentcloudapi.cls.android.ClsDataAPI;
import com.tencentcloudapi.cls.android.exceptions.InvalidDataException;
import com.tencentcloudapi.cls.android.producer.common.LogItem;
import com.tencentcloudapi.cls.android.scheme.Span;
import com.tencentcloudapi.cls.android.scheme.SpanBuilder;
import com.tencentcloudapi.cls.android.utils.AppUtils;
import com.tencentcloudapi.cls.android.utils.DeviceUtils;
import com.tencentcloudapi.cls.android.scheme.ISpanProvider;
import com.tencentcloudapi.cls.android.scheme.Resource;
import com.tencentcloudapi.cls.android.scheme.Attribute;
import com.tencentcloudapi.cls.android.utils.TimeUtils;
import com.tencentcloudapi.cls.android.utils.Utdid;
import com.tencentcloudapi.cls.plugin.network_diagnosis.network.DetectCallback;
import com.tencentcloudapi.cls.plugin.network_diagnosis.network.Diagnosis;
import com.tencentcloudapi.cls.plugin.network_diagnosis.network.DnsConfig;
import com.tencentcloudapi.cls.plugin.network_diagnosis.network.HttpConfig;
import com.tencentcloudapi.cls.plugin.network_diagnosis.network.MtrConfig;
import com.tencentcloudapi.cls.plugin.network_diagnosis.network.PingConfig;
import com.tencentcloudapi.cls.plugin.network_diagnosis.network.TcpPingConfig;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

public class NetworkDiagnosis implements INetworkDiagnosis {
    private static final String TAG = "CLSNetworkDiagnosis";
    private static final Pattern REPORTABLE_HOST = Pattern.compile("[\\p{L}\\p{N}._:%\\[\\]-]{1,255}");
    private ISpanProvider spanProvider;
    private ClsConfigOptions mConfig;
    private Context mContext;
    private Map<String, String> extensions = new LinkedHashMap<>();

    private String mToken;

    private String mTopicId;

    private String mNetworkAppId;
    private String mAppKey;
    private String mUin;

    protected void onPreInit(Context context, ClsConfigOptions mConfig, Map<String, String> ext, String token, String topicId) {
        this.mContext = context;
        this.mConfig = mConfig;
        if (null != ext && !ext.isEmpty()) {
            try {
                Map<String, String> o = new LinkedHashMap<>();
                for(String key : ext.keySet()) {
                    o.put(key, ext.get(key));
                }
                this.extensions = o;
            } catch (Exception e) {
                CLSLog.printStackTrace(e);
            }
        }
        if (!TextUtils.isEmpty(token)) {
            this.mToken = token;
            String t = null;
            try {
                byte[] decoded = Base64.decode(token, Base64.DEFAULT);
                if (null != decoded && decoded.length > 0) {
                    t = new String(decoded);
                }
            } catch (IllegalArgumentException e) {
                // token 不是合法 Base64，静默降级，避免 CLS.Exception 红栈刷屏
                CLSLog.w(TAG, "token is not a valid Base64 string, skip parsing: " + e.getMessage());
            }
            if (!TextUtils.isEmpty(t)) {
                try {
                    JSONObject tokenJson = new JSONObject(t);
                    if (tokenJson.has("topic_id")) {
                        this.mTopicId = tokenJson.getString("topic_id");
                    }
                    if (tokenJson.has("n_a_id")) {
                        this.mNetworkAppId = tokenJson.getString("n_a_id");
                    }
                    if (tokenJson.has("key")) {
                        this.mAppKey = tokenJson.getString("key");
                    }
                    if (tokenJson.has("uin")) {
                        this.mUin = tokenJson.getString("uin");
                    }
                } catch (JSONException e) {
                    CLSLog.printStackTrace(e);
                }
            } else {
                CLSLog.w(TAG, "token is empty after Base64 decode, skip parsing.");
            }
            // token 解析失败也允许回退到显式传入的 topicId
            if (TextUtils.isEmpty(this.mTopicId) && !TextUtils.isEmpty(topicId)) {
                this.mTopicId = topicId;
            }
        } else {
            if (null != topicId) {
                this.mTopicId = topicId;
            }
        }


        initializeDefaultSpanProvider(this.mContext);
        Diagnosis.init(context, mNetworkAppId, mAppKey, mUin, this.mConfig);
        CLSNetworkDiagnosis.getInstance().setNetworkDiagnosis(this);
    }

    protected void initializeDefaultSpanProvider(Context context) {
        this.spanProvider = new ISpanProvider() {
            @Override
            public Resource provideResource() {
                Resource resource = Resource.of();
                addResourceField(resource, "device.id", () -> Utdid.getInstance().getUtdid(context));
                addResourceField(resource, "app.version", () -> AppUtils.getAppVersion(context));
                addResourceField(resource, "app.versionCode", () -> AppUtils.getAppVersionCode(context));
                addResourceField(resource, "app.name", () -> AppUtils.getAppName(context));
                addResourceField(resource, "device.resolution", () -> DeviceUtils.getResolution(context));
                addResourceField(resource, "net.access", () -> DeviceUtils.getAccessName(context));
                addResourceField(resource, "net.access_subtype", () -> DeviceUtils.getAccessSubTypeName(context));
                addResourceField(resource, "carrier", () -> DeviceUtils.getCarrier(context));
                addResourceField(resource, "os.root", DeviceUtils::isRoot);
                return resource;
            }

            @Override
            public List<Attribute> provideAttribute() {
               return Attribute.of(
                        Pair.create("page.name", AppUtils.getTopActivity())
                );
            }
        };
    }

    interface ResourceField { Object read(); }

    static void addResourceField(Resource resource, String key, ResourceField field) {
        try {
            resource.add(key, field.read());
        } catch (RuntimeException e) {
            // An unavailable Android service must not discard the other fields or the probe itself.
            CLSLog.w(TAG, "Cannot collect resource field: " + key);
        }
    }

    // Enrich the result before it is used by both net.origin and the client callback.
    static void fillFailedTarget(JSONObject result, Type type, String requestedTarget) throws JSONException {
        if (result == null || requestedTarget == null || requestedTarget.isEmpty()) return;
        if (result.optInt("errCode") == 0 && result.optInt("bindFailed") == 0
                && !result.optBoolean("bindFailed")) return;

        String field;
        switch (type) {
            case PING:
            case MTR: field = "host"; break;
            case DNS:
            case TCPPING: field = "domain"; break;
            case HTTP: field = "url"; break;
            default: return;
        }
        if (!result.isNull(field) && !result.optString(field).isEmpty()) return;
        if (type == Type.HTTP) {
            // A fallback URL identifies the endpoint without copying credentials, paths or signed query strings.
            HttpUrl url = HttpUrl.parse(requestedTarget);
            if (url == null) return;
            requestedTarget = new HttpUrl.Builder().scheme(url.scheme()).host(url.host()).port(url.port()).build().toString();
        } else if (!REPORTABLE_HOST.matcher(requestedTarget).matches()) {
            return;
        }
        result.put(field, requestedTarget);
    }

    void report(Callback callback, JSONObject msg, Map<String, String> ext, Type type,
                String requestedTarget, String taskId, long startTime) {
        String method = type.value;
        if (null == msg) {
            CLSLog.w(TAG, "msg is empty.");
            return;
        }
        try {
            msg.put("method", method);
            msg.put("task_id", taskId);
            msg.put("network_app_id", this.mNetworkAppId);
            msg.put("src", "app");
            fillFailedTarget(msg, type, requestedTarget);
            msg.put("userEx", new JSONObject(this.extensions));
            if (ext != null) {
                msg.put("detectEx", new JSONObject(ext));
            }
        } catch (JSONException e) {
           CLSLog.printStackTrace(e);
        }
        try {
            Span span = createSpanBuilder(msg, method).setStart(startTime).build();
            span.end();
            trackDiagnosisLog(span.toLogItem());
        } catch (Exception e) {
            CLSLog.printStackTrace(e);
        }
        handleCallback(callback, msg, method);
    }

    void trackDiagnosisLog(LogItem item) throws InvalidDataException {
        ClsDataAPI api = ClsDataAPI.sharedInstance(this.mContext);
        if (TextUtils.isEmpty(this.mTopicId)) {
            api.trackLog(item);
        } else {
            api.trackLog(this.mTopicId, item);
        }
    }

    public void handleCallback(Callback callback, JSONObject msg, String method) {
        if (null == callback || null == msg) {
            return;
        }
        callback.onComplete(Response.response(Type.of(method), msg.toString()));
    }

    private SpanBuilder createSpanBuilder(JSONObject msg, String method) {
        CLSLog.v(TAG, "network diagnosis result: method=" + method + ", result: " + msg);
        SpanBuilder builder = new SpanBuilder("network_diagnosis", this.spanProvider);
        builder.addAttribute(
                Attribute.of(
                        Pair.create("net.type", method),
                        Pair.create("net.origin", msg)
                )
        );
        return builder;
    }

    @Override
    public void updateExtensions(Map<String, String> extension) {
        try {
            Map<String, String> o = new LinkedHashMap<>();
            for(String key : extension.keySet()) {
                o.put(key, extension.get(key));
            }
            this.extensions = o;
        } catch (Exception e) {
            CLSLog.printStackTrace(e);
        }
    }


    @Override
    public void ping(PingRequest request) {
       ping(request, null);
    }

    @Override
    public void ping(PingRequest request, Callback callback) {
        if (null == request || TextUtils.isEmpty(request.domain)) {
            if (null != callback) {
                callback.onComplete(Response.error("PingRequest is null or domain is empty.", Type.PING));
            }
            return;
        }
        final String requestedTarget = request.domain;
        String taskId = UUID.randomUUID().toString();
        long startTime = TimeUtils.instance.now();
        final PingConfig config = new PingConfig(
                taskId,
                requestedTarget,
                request.size,
                request.maxTimes,
                request.timeout,
                new DetectCallback() {
                    @Override
                    public void onComplete(JSONObject result) {
                        report(callback, result, request.extension, Type.PING, requestedTarget, taskId, startTime);
                    }
                }
        );
        config.multiplePortsDetect = request.multiplePortsDetect;
        Diagnosis.startPing(config);
    }

    @Override
    public void http(HttpRequest request) {
        http(request, null);
    }

    @Override
    public void http(HttpRequest request, Callback callback) {
        if (null == request || TextUtils.isEmpty(request.domain)) {
            if (null != callback) {
                callback.onComplete(Response.error("HttpRequest is null or domain is empty.", Type.HTTP));
            }
            return;
        }
        final String requestedTarget = request.domain;
        String taskId = UUID.randomUUID().toString();
        long startTime = TimeUtils.instance.now();
        final HttpConfig config = new HttpConfig(
                taskId,
                requestedTarget,
                request.ip,
                request.timeout,
                request.downloadBytesLimit,
                request.headerOnly,
                null != request.credential ? new com.tencentcloudapi.cls.plugin.network_diagnosis.network.HttpCredential(
                        request.credential.getSslContext(),
                        request.credential.getTrustManager()
                ) : null,
                new DetectCallback() {
                    @Override
                    public void onComplete(JSONObject result) {
                        report(callback, result, request.extension, Type.HTTP, requestedTarget, taskId, startTime);
                    }
                }
        );
        config.multiplePortsDetect = request.multiplePortsDetect;
        Diagnosis.startHttpPing(config);
    }

    @Override
    public void tcpPing(TcpPingRequest request) {
        tcpPing(request, null);
    }

    @Override
    public void tcpPing(TcpPingRequest request, Callback callback) {
        if (null == request || TextUtils.isEmpty(request.domain)) {
            if (null != callback) {
                callback.onComplete(Response.error("TcpRequest is null or domain is empty.", Type.PING));
            }
            return;
        }
        final String requestedTarget = request.domain;
        String taskId = UUID.randomUUID().toString();
        long startTime = TimeUtils.instance.now();
        final TcpPingConfig config = new TcpPingConfig(
                taskId,
                requestedTarget,
                request.port <= 0 ? 80 : request.port,
                request.maxTimes <= 0 ? 1 : request.maxTimes,
                request.timeout <= 0 ? 3000 : request.timeout,
                new DetectCallback() {
                    @Override
                    public void onComplete(JSONObject result) {
                        try {
                            if (null != result) {
                                result.put("userEx", extensions);
                            }
                        } catch(Exception e) {
                            CLSLog.printStackTrace(e);
                        }
                        report(callback, result, request.extension, Type.TCPPING, requestedTarget, taskId, startTime);
                    }
                }
        );

        if (null != request.payload && !request.payload.isEmpty()) {
            config.setPayload(request.payload);
        }

        config.multiplePortsDetect = request.multiplePortsDetect;
        Diagnosis.startTcpPing(config);
    }

    @Override
    public void dns(DnsRequest request) {
        dns(request, null);
    }

    @Override
    public void dns(DnsRequest request, Callback callback) {
        if (null == request || TextUtils.isEmpty(request.domain)) {
            if (null != callback) {
                callback.onComplete(Response.error("DnsRequest is null or domain is empty.", Type.PING));
            }
            return;
        }
        final String requestedTarget = request.domain;
        String taskId = UUID.randomUUID().toString();
        long startTime = TimeUtils.instance.now();
        final DnsConfig config = new DnsConfig(
                taskId,
                request.nameServer,
                requestedTarget,
                request.type,
                request.timeout <= 0 ? 3000 : request.timeout,
                new DetectCallback() {
                    @Override
                    public void onComplete(JSONObject result) {
                        try {
                            if (null != result) {
                                result.put("userEx", extensions);
                            }
                        } catch(Exception e) {
                            CLSLog.printStackTrace(e);
                        }
                        report(callback, result, request.extension, Type.DNS, requestedTarget, taskId, startTime);
                    }
                },
                ""
        );
        config.multiplePortsDetect = request.multiplePortsDetect;
        Diagnosis.startDns(config);
    }

    @Override
    public void mtr(MtrRequest request) {
        mtr(request, null);
    }

    @Override
    public void mtr(MtrRequest request, Callback callback) {
        if (null == request || TextUtils.isEmpty(request.domain)) {
            if (null != callback) {
                callback.onComplete(Response.error("MtrRequest is null or domain is empty.", Type.MTR));
            }
            return;
        }
        final String requestedTarget = request.domain;
        String taskId = UUID.randomUUID().toString();
        long startTime = TimeUtils.instance.now();
        final MtrConfig config = new MtrConfig(
                taskId,
                requestedTarget,
                request.maxTTL,
                request.maxPaths,
                request.maxTimes,
                request.timeout,
                new DetectCallback() {
                    @Override
                    public void onComplete(JSONObject result) {
                        try {
                            if (null != result) {
                                result.put("userEx", extensions);
                            }
                        } catch(Exception e) {
                            CLSLog.printStackTrace(e);
                        }
                        report(callback, result, request.extension, Type.MTR, requestedTarget, taskId, startTime);
                    }
                },
                ""
        );
        config.protocol = request.protocol.protocol;
        config.multiplePortsDetect = request.multiplePortsDetect;
        Diagnosis.startMtr(config);
    }
}