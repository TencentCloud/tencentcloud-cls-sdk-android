package com.tencentcloudapi.cls.plugin.network_diagnosis.network;

import static com.tencentcloudapi.cls.plugin.network_diagnosis.network.Utils.calculateStdDevOptimized;

import android.annotation.SuppressLint;
import android.net.Network;
import com.tencentcloudapi.cls.android.CLSLog;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;


public class DetectTcpPing {
    public static final int TimeOut = -3;
    public static final int NotReach = -2;
    public static final int UnknownHost = -4;

    DetectTcpPing() {
    }

    private String getIp(String host) throws UnknownHostException {
        InetAddress i = InetAddress.getByName(host);
        return i.getHostAddress();
    }

    private JSONObject buildFailure(TcpPingConfig config, String connectionType, JSONObject netInfo,
                                    int code, IOException error) throws JSONException {
        JSONObject result = new JSONObject();
        result.put("domain", config.domain);
        result.put("port", config.port);
        result.put("interface", connectionType);
        result.put("netInfo", netInfo);
        result.put("errCode", code);
        result.put("errMsg", error.getMessage());
        return result;
    }

    @SuppressLint("DefaultLocale")
    public JSONObject doDetectTcpPing(String taskId, String connectionType, Network network, JSONObject netInfo, TcpPingConfig config) {
        try {
            long dnsStart = System.nanoTime();
            String ip;
            try {
                ip = getIp(config.domain);
            } catch (UnknownHostException e) {
                CLSLog.printStackTrace(e);
                return buildFailure(config, connectionType, netInfo, UnknownHost, e);
            }
            long dnsEnd = System.nanoTime();
            float dnsTime = (float) (dnsEnd-dnsStart)/1000000;
            InetSocketAddress server = new InetSocketAddress(ip, config.port);
            float[] times = new float[config.maxTimes];
            int index = -1;
            int dropped = 0;
            for (int i = 0; i < config.maxTimes; i++) {
                long start = System.nanoTime();
                try {
                    connect(network, server, config.timeout, config.payload);
                } catch (IOException e) {
                    int code = NotReach;
                    if (e instanceof SocketTimeoutException) {
                        code = TimeOut;
                    } else if (e instanceof UnknownHostException) {
                        code = UnknownHost;
                    }
                    if (i == 0) {
                        JSONObject result = buildFailure(config, connectionType, netInfo, code, e);
                        result.put("host_ip", ip);
                        result.put("dnsTime", String.format("%.2f", dnsTime));
                        return result;
                    } else {
                        dropped++;
                    }
                }
                long end = System.nanoTime();
                float t = (float) (end-start)/1000000;
                times[i] = t;
                index = i;
                try {
                    if (100 > t && t > 0) {
                        Thread.sleep(100 - (int) t);
                    }
                } catch (InterruptedException ie) {
                    // 恢复中断状态，避免上层无法感知。
                    // 不直接 break：当前 startTask 消费线程实际不使用中断机制，保持行为向后兼容。
                    Thread.currentThread().interrupt();
                } catch (Throwable e) {
                    CLSLog.e("DetectTcpPing", "sleep error: " + e.getMessage());
                }
            }
            return buildResult(taskId, connectionType, netInfo, config, ip, times, index, dropped, dnsTime);
        } catch (Throwable e) {
            // 兼容捕获 Error（如 OOM、UnsatisfiedLinkError），避免探测线程因未捕异常直接终止
           CLSLog.printStackTrace(e);
        }
        return null;
    }

    private void connect(Network network, InetSocketAddress socketAddress, int timeout, String payload) throws IOException {
        Socket socket = null;
        OutputStream outputStream = null;
        try {
            if (null != network) {
                socket = network.getSocketFactory().createSocket();
            } else {
                socket = new Socket();
            }
            socket.connect(socketAddress, timeout);
            if (payload != null && !payload.isEmpty()) {
                outputStream = socket.getOutputStream();
                outputStream.write(payload.getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
            }
        } catch (IOException e) {
            CLSLog.printStackTrace(e);
            throw e;
        } finally {
            // 先关 OutputStream（会 flush），再关 Socket。
            // 不能先关 Socket 后再关 OutputStream：那样 OutputStream.close() 内部可能 flush 到已关闭的 socket，
            // 既会抛 IOException，也可能在 “一个 fd 多个封装线” 的情况下触发意外行为。
            if (outputStream != null) {
                try {
                    outputStream.close();
                } catch (IOException e) {
                    CLSLog.printStackTrace(e);
                }
            }
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException e) {
                    CLSLog.printStackTrace(e);
                }
            }
        }
    }

    @SuppressLint("DefaultLocale")
    private JSONObject buildResult(String taskId, String connectionType, JSONObject netInfo,
                                   TcpPingConfig config, String ip, float[] times, int index,
                                   int dropped, float dnsTime) {
        float sum = 0;
        float min = 1000000;
        float max = 0;
        for (int i = 0; i <= index; i++) {
            float t = times[i];
            if (t > max) {
                max = t;
            }
            if (t < min) {
                min = t;
            }
            sum += t;
        }

        float stddev = (float) calculateStdDevOptimized(times, true);
        JSONObject o = new JSONObject();
        try {
            o.put("host", config.domain);
            o.put("host_ip", ip);
            o.put("port", config.port);
            o.put("dnsTime",  String.format("%.2f", dnsTime));
            o.put("task_id", taskId);
            o.put("count", config.maxTimes);
            o.put("interface", connectionType);
            o.put("loss",  String.format("%.2f", (float) dropped / (float) config.maxTimes));
            o.put("latency_max", String.format("%.2f", max));
            o.put("latency_min", String.format("%.2f", min));
            o.put("latency", String.format("%.2f", sum / (index + 1)));
            o.put("stddev", String.format("%.2f", stddev));
            o.put("total", String.format("%.2f", sum));
            o.put("responseNum", config.maxTimes - dropped);
            o.put("bindFailed", 0);
            o.put("netInfo", netInfo);
        } catch (JSONException e) {
            CLSLog.printStackTrace(e);
        }
        return o;
    }

}
