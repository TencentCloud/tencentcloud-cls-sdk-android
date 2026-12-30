package com.tencentcloudapi.cls.android.producer;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Message;
import android.text.TextUtils;

import com.tencentcloudapi.cls.android.CLSLog;
import com.tencentcloudapi.cls.android.ClsConfigOptions;
import com.tencentcloudapi.cls.android.Credential;
import com.tencentcloudapi.cls.android.TrackLogEventCallBack;
import com.tencentcloudapi.cls.android.exceptions.ConnectErrorException;
import com.tencentcloudapi.cls.android.exceptions.InvalidDataException;
import com.tencentcloudapi.cls.android.exceptions.ResponseErrorException;
import com.tencentcloudapi.cls.android.producer.common.Constants;
import com.tencentcloudapi.cls.android.producer.common.Logs;
import com.tencentcloudapi.cls.android.producer.data.adapter.DbAdapter;
import com.tencentcloudapi.cls.android.producer.data.adapter.DbParams;
import com.tencentcloudapi.cls.android.producer.data.adapter.EventData;
import com.tencentcloudapi.cls.android.producer.http.comm.HttpMethod;
import com.tencentcloudapi.cls.android.producer.util.AuthUtils;
import com.tencentcloudapi.cls.android.producer.util.LZ4Encoder;
import com.tencentcloudapi.cls.android.producer.util.NetworkUtils;
import com.tencentcloudapi.cls.android.producer.util.QcloudClsSignature;
import com.tencentcloudapi.cls.android.producer.util.Utils;

import org.json.JSONArray;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

public class EventMessages {
    private static final String TAG = "CLS.EventMessages";

    private static final AtomicLong BATCH_ID = new AtomicLong(0);

    private final String producerHash;
    private static final int FLUSH_QUEUE = 3;
    private static final int DELETE_ALL = 4;
    private static final int FLUSH_SCHEDULE = 5;
    private static final int FLUSH_INSTANT_EVENT = 7;
    private final Worker mWorker;
    private final Context mContext;
    private final DbAdapter mDbAdapter;

    private static final Map<Context, EventMessages> S_INSTANCES = new HashMap<>();

    private final ClsConfigOptions mClsConfigOptions;

    /**
     * 是否停止
     */
    private boolean isStop = false;

    public void stop() {
        isStop = true;
    }
    public boolean isStopped() {
        return isStop;
    }

    /**
     * 不要直接调用，通过 getInstance 方法获取实例
     */
    private EventMessages(final Context context, ClsConfigOptions clsConfigOptions) {
        mContext = context;
        mDbAdapter = DbAdapter.getInstance(context);
        mWorker = new Worker();
        mClsConfigOptions = clsConfigOptions;
        producerHash = Utils.generateProducerHash(0);
    }

    /**
     * 获取 AnalyticsMessages 对象
     *
     * @param messageContext Context
     */
    public static EventMessages getInstance(final Context messageContext, ClsConfigOptions clsConfigOptions) {
        synchronized (S_INSTANCES) {
            final Context appContext = messageContext.getApplicationContext();
            final EventMessages ret;
            if (!S_INSTANCES.containsKey(appContext)) {
                ret = new EventMessages(appContext, clsConfigOptions);
                S_INSTANCES.put(appContext, ret);
            } else {
                ret = S_INSTANCES.get(appContext);
            }
            return ret;
        }
    }

    public static EventMessages getInstance(Context context) {
        return S_INSTANCES.get(context);
    }

    public int addLogEvent(String event) {
        try {
            return mDbAdapter.addLogEvent(event);
        } catch (Exception e) {
            CLSLog.i(TAG, "add log event error:" + e);
        }
        return -1;
    }


    public void flushEventMessage(boolean isSendImmediately) {
        try {
            synchronized (mDbAdapter) {
                final Message m = Message.obtain();
                m.what = FLUSH_QUEUE;
                if (isSendImmediately) {
                    mWorker.runMessage(m);
                } else {
                    mWorker.runMessageOnce(m, mClsConfigOptions.getFlushInterval());
                }
            }
        } catch (Exception e) {
            CLSLog.i(TAG, "enqueueEventMessage error:" + e);
        }
    }

    public void flushInstanceEvent() {
        try {
            final Message m = Message.obtain();
            m.what = FLUSH_INSTANT_EVENT;

            mWorker.runMessage(m);
        } catch (Exception e) {
            CLSLog.printStackTrace(e);
        }
    }

    public void flush() {
        try {
            final Message m = Message.obtain();
            m.what = FLUSH_QUEUE;
            mWorker.runMessage(m);
        } catch (Exception e) {
            CLSLog.printStackTrace(e);
        }
    }

    public void flushScheduled() {
        try {
            if (isStop) {
                CLSLog.i(TAG, "EventMessage stop flushScheduled");
                return;
            }
            final Message m = Message.obtain();
            m.what = FLUSH_SCHEDULE;
            mWorker.runMessageOnce(m, mClsConfigOptions.getFlushInterval());
        } catch (Exception e) {
            CLSLog.printStackTrace(e);
        }
    }

    public void deleteAll() {
        try {
            final Message m = Message.obtain();
            m.what = DELETE_ALL;

            mWorker.runMessage(m);
        } catch (Exception e) {
            CLSLog.printStackTrace(e);
        }
    }

    private boolean sendCheck() {
        try {
            if (TextUtils.isEmpty(mClsConfigOptions.getEndpoint())) {
                CLSLog.i(TAG, "CLS Server endpoint is null or empty.");
                return false;
            }

            //不符合同步数据的网络策略
            String networkType = NetworkUtils.networkType(mContext);
            if (!NetworkUtils.isShouldFlush(networkType, mClsConfigOptions.getNetworkTypePolicy())) {
                CLSLog.i(TAG, String.format("Invalid NetworkType = %s", networkType));
                return false;
            }
            //无网络
            if (!NetworkUtils.isNetworkAvailable(mContext)) {
                return false;
            }
        } catch (Exception e) {
            CLSLog.printStackTrace(e);
            return false;
        }
        return true;
    }

    private boolean cleanupEvents(JSONArray eventIds, boolean is_instant_event) {
        int count = 0;
        boolean isContinue = true;
        try {
            count = mDbAdapter.cleanupEvents(eventIds, is_instant_event);
        } catch (Exception e) {
            CLSLog.printStackTrace(e);
            isContinue = false;
        }
        CLSLog.i(TAG, String.format(Locale.CHINA, "Events flushed. [left = %d]", count));
        return isContinue;
    }

    private boolean sendEvents(String topic, JSONArray eventIds, Logs.LogGroup.Builder logGroupBuilder, boolean is_instant_event) {
        if (!uploadEvents(topic, logGroupBuilder, producerHash, mClsConfigOptions,
                path -> (HttpURLConnection) new URL(path).openConnection())) {
            BATCH_ID.decrementAndGet();
            return false;
        }
        return cleanupEvents(eventIds, is_instant_event);
    }

    interface ConnectionFactory {
        HttpURLConnection open(String path) throws IOException;
    }

    // 只在最终结果确定后回调。返回 true 表示成功或永久错误，可以清理这批事件。
    static boolean uploadEvents(String topic, Logs.LogGroup.Builder logGroupBuilder, String producerHash,
                                ClsConfigOptions config, ConnectionFactory connections) {
        boolean deleteEvents = true;
        String errorMessage = null;
        try {
            byte[] body;
            try {
                logGroupBuilder.setContextFlow(Utils.generatePackageId(producerHash, BATCH_ID));
                for (Map.Entry<String, String> entry : config.getTag().entrySet()) {
                    logGroupBuilder.addLogTags(Logs.LogTag.newBuilder().setKey(entry.getKey()).setValue(entry.getValue()));
                }
                body = LZ4Encoder.compressToLhLz4Chunk(Logs.LogGroupList.newBuilder()
                        .addLogGroupList(logGroupBuilder).build().toByteArray());
            } catch (Exception e) {
                throw new InvalidDataException(e.getMessage());
            }
            HashMap<String, String> params = new HashMap<>(1);
            params.put(Constants.TOPIC_ID, topic);
            String path = config.getEndpoint() + Constants.UPLOAD_LOG_RESOURCE_URI + "?topic_id=" + topic;
            for (int attempt = 0; attempt < 2; attempt++) {
                HashMap<String, String> headers = new HashMap<>();
                headers.put(Constants.CONST_CONTENT_LENGTH, String.valueOf(body.length));
                headers.put(Constants.CONST_CONTENT_TYPE, Constants.CONST_PROTO_BUF);
                headers.put(Constants.CONST_HOST, config.getHost());
                Credential credential = config.getCredential();
                AuthUtils.RequestAuth auth = AuthUtils.applyRequestAuth(HttpMethod.POST.toString(),
                        Constants.UPLOAD_LOG_RESOURCE_URI, params, headers, credential.getSecretId(),
                        credential.getSecretKey(), credential.getToken(), credential.getUin(), 86400000);
                headers.put("x-cls-compress-type", "lz4");
                headers.put("x-cls-add-source", "1");
                headers.put("User-Agent", Constants.SDK_USER_AGENT);
                try {
                    sendHttpRequest(connections, path, body, headers, auth);
                    break;
                } catch (ResponseErrorException e) {
                    if (!e.isClockSkewUpdated() || attempt > 0) {
                        throw e;
                    }
                    CLSLog.i(TAG, "clock skew detected, retry with calibrated server time offset=" + QcloudClsSignature.getServerTimeOffsetMs());
                }
            }
        } catch (ConnectErrorException e) {
            deleteEvents = false;
            errorMessage = "Connection error: " + e.getMessage();
        } catch (InvalidDataException e) {
            errorMessage = "Invalid data: " + e.getMessage();
        } catch (ResponseErrorException e) {
            deleteEvents = isDeleteEventsByCode(e.getHttpCode()) && !e.isClockSkewUpdated();
            errorMessage = "ResponseErrorException: " + e.getMessage();
        } catch (Exception e) {
            deleteEvents = false;
            errorMessage = "Exception: " + e.getMessage();
        }
        TrackLogEventCallBack callback = config.getCallback();
        if (errorMessage != null) {
            CLSLog.i(TAG, errorMessage);
            if (callback != null) {
                callback.onCompletion(TrackLogEventCallBack.FAIL, errorMessage);
            }
        } else if (callback != null) {
            callback.onCompletion(TrackLogEventCallBack.SUCCESS, "success");
        }
        return deleteEvents;
    }

    private void sendData(boolean is_instant_event)  {
        if (!sendCheck()) {
            return;
        }

        while (true) {
            Map<String, EventData> eventsData;
            synchronized (mDbAdapter) {
                eventsData = mDbAdapter.generateDataString(DbParams.TABLE_EVENTS, mClsConfigOptions.getFlushBulkSize(), is_instant_event);
            }
            if (null == eventsData || eventsData.isEmpty() || Objects.requireNonNull(eventsData.get("AllEventIds")).getEventIds().length() <= 0) {
                return;
            }
            // 遍历所有 key
            for (String key : eventsData.keySet()) {
                JSONArray eventIds = Objects.requireNonNull(eventsData.get(key)).getEventIds();
                Logs.LogGroup.Builder logGroupBuilder = Objects.requireNonNull(eventsData.get(key)).getLogs();
                if (null == eventIds || eventIds.length() <= 0 || key.equals("AllEventIds")) {
                    continue;
                }
                if (key.equals("InvalidIds")) {
                    cleanupEvents(eventIds, is_instant_event);
                    continue;
                }
                String topic = key;
                if (key.equals("OldEventData")) {
                   topic = mClsConfigOptions.getTopicId();
                }
                if (!sendEvents(topic, eventIds, logGroupBuilder, is_instant_event)) {
                   return;
                }
            }
        }
    }

    @SuppressLint("DefaultLocale")
    private static void sendHttpRequest(ConnectionFactory connections, String path, byte[] body,
                                        Map<String, String> headers, AuthUtils.RequestAuth auth)
            throws ConnectErrorException, ResponseErrorException {
        HttpURLConnection connection = null;
        OutputStream out = null;
        BufferedOutputStream bout = null;
        try {
            connection = connections.open(path);
            connection.setDoOutput(true);
            connection.setRequestMethod("POST");
            //设置连接超时时间
            connection.setConnectTimeout(60 * 1000);
            //设置读取超时时间
            connection.setReadTimeout(60 * 1000);
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                connection.setRequestProperty(entry.getKey(), entry.getValue());
            }
            out = connection.getOutputStream();
            bout = new BufferedOutputStream(out);
            bout.write(body);
            bout.flush();

            int responseCode = connection.getResponseCode();
            boolean clockSkew = false;
            if (responseCode == HttpURLConnection.HTTP_UNAUTHORIZED) {
                String serverTime = connection.getHeaderField(Constants.CONST_X_SLS_SERVER_TIME);
                if (serverTime != null) {
                    try {
                        clockSkew = auth.shouldRetryUnauthorized(Double.parseDouble(serverTime));
                    } catch (NumberFormatException e) {
                        CLSLog.i(TAG, "invalid x-cls-server-time");
                    }
                }
            }
            String requestID = connection.getHeaderField(Constants.CONST_X_SLS_REQUESTID);
            CLSLog.i("CLS.SendHttpRequest", String.format("ret_code: %d, request_id: %s", responseCode, requestID));
            if (responseCode < HttpURLConnection.HTTP_OK || responseCode >= HttpURLConnection.HTTP_MULT_CHOICE) {
                throw new ResponseErrorException(String.format("flush failure, response code '%d', request id '%s'",
                        responseCode, requestID), responseCode, clockSkew);
            }
        } catch (IOException e) {
            throw new ConnectErrorException(e);
        } finally {
            closeStream(bout, out, null, connection);
        }
    }

    public static byte[] slurp(final InputStream inputStream)
            throws IOException {
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int nRead;
        byte[] data = new byte[8192];
        while ((nRead = inputStream.read(data, 0, data.length)) != -1) {
            buffer.write(data, 0, nRead);
        }
        buffer.flush();
        return buffer.toByteArray();
    }
    public static void closeStream(BufferedOutputStream bout, OutputStream out, InputStream in, HttpURLConnection connection) {
        if (null != bout) {
            try {
                bout.close();
            } catch (Exception e) {
                CLSLog.i(TAG, e.getMessage());
            }
        }

        if (null != out) {
            try {
                out.close();
            } catch (Exception e) {
                CLSLog.i(TAG, e.getMessage());
            }
        }

        if (null != in) {
            try {
                in.close();
            } catch (Exception e) {
                CLSLog.i(TAG, e.getMessage());
            }
        }

        if (null != connection) {
            try {
                connection.disconnect();
            } catch (Exception e) {
                CLSLog.i(TAG, e.getMessage());
            }
        }
    }

    /**
     * 在服务器正常返回状态码的情况下，目前只有 (>= 500 && < 600) || 429 || 408 || 403 才不删数据。
     * 401 默认删除，强鉴权请求的签名时钟明显偏离服务端时例外。
     *
     * @param httpCode 状态码
     * @return true: 删除数据，false: 不删数据
     */
    static boolean isDeleteEventsByCode(int httpCode) {
        if (httpCode >= HttpURLConnection.HTTP_INTERNAL_ERROR) {
            return false;
        }
        return httpCode != HttpURLConnection.HTTP_CLIENT_TIMEOUT && httpCode != 429
                && httpCode != HttpURLConnection.HTTP_FORBIDDEN;
    }

    // Worker will manage the (at most single) IO thread associated with
    private class Worker {

        private final Object mHandlerLock = new Object();
        private final Handler mHandler;

        Worker() {
            final HandlerThread thread =
                    new HandlerThread("com.tencentcloudapi.cls.android.producer.AnalyticsMessages.Worker",
                            Thread.MIN_PRIORITY);
            thread.start();
            mHandler = new EventMessageHandler(thread.getLooper());
        }

        void runMessage(Message msg) {
            synchronized (mHandlerLock) {
                // We died under suspicious circumstances. Don't try to send any more events.
                if (mHandler == null) {
                    CLSLog.i(TAG, "Dead worker dropping a message: " + msg.what);
                } else {
                    mHandler.sendMessage(msg);
                }
            }
        }

        void runMessageOnce(Message msg, long delay) {
            synchronized (mHandlerLock) {
                // We died under suspicious circumstances. Don't try to send any more events.
                if (mHandler == null) {
                    CLSLog.i(TAG, "Dead worker dropping a message: " + msg.what);
                } else {
                    if (!mHandler.hasMessages(msg.what)) {
                        mHandler.sendMessageDelayed(msg, delay);
                    }
                }
            }
        }

        private class EventMessageHandler extends Handler {

            EventMessageHandler(Looper looper) {
                super(looper);
            }

            @Override
            public void handleMessage(Message msg) {
                try {
                    if (msg.what == FLUSH_QUEUE) {
                        sendData(true);
                        sendData(false);
                    } else if (msg.what == DELETE_ALL) {
                        try {
                            mDbAdapter.deleteAllEvents();
                        } catch (Exception e) {
                            CLSLog.printStackTrace(e);
                        }
                    } else if (msg.what == FLUSH_SCHEDULE) {
                        flushScheduled();
                        sendData(false);
                    } else if (msg.what == FLUSH_INSTANT_EVENT) {
                        sendData(true);
                    } else {
                        CLSLog.i(TAG, "Unexpected message received by CLSData worker: " + msg);
                    }
                } catch (final RuntimeException e) {
                    CLSLog.i(TAG, e.getMessage());
                }
            }
        }
    }

}
