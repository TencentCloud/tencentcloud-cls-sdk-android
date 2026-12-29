package com.tencentcloudapi.cls.plugin.network_diagnosis.network;


import android.annotation.SuppressLint;
import android.app.Application;
import android.content.Context;
import android.net.Network;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import com.tencentcloudapi.cls.android.CLSLog;
import com.tencentcloudapi.cls.android.ClsConfigOptions;
import com.tencentcloudapi.cls.plugin.network_diagnosis.network.Channel.ConnectionType;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;


/**
 * @author farmerx
 */
public class Diagnosis {
    private static final String TAG = Diagnosis.class.getCanonicalName();
    private static boolean mInvited;

    private static ConcurrentLinkedQueue<DetectConfig> configQueue = new ConcurrentLinkedQueue<>();

    public Diagnosis() {
    }

    public static void init(Context context, String networkAppId, String appKey, String uin, ClsConfigOptions mConfig) {
        Application application = (Application) context.getApplicationContext();
        Utils.storeApplication(application);
        Utils.storeNetworkAppIdId(networkAppId);
        Utils.storeUin(uin);
        Utils.storeAppKey(appKey);
        Utils.storeConfig(mConfig);
        startTask();
    }

    private static native String PingDetect(String target, int size, int maxTimes, int timeout, int interval, int prefer, SocketBinder binder);

    private static native String DnsDetect(String domain, Object dnsServers, int timeout, int prefer, SocketBinder binder);

    private static native String MtrDetect(String target, String protocol, int maxTtl, int timeout, int times, int prefer, String interface_name, SocketBinder binder);

    static final int NATIVE_LIBRARY_UNAVAILABLE = -9005;

    interface NativeLibrary {
        void load();
    }

    static volatile NativeLibrary nativeLibrary = () -> System.loadLibrary("clsnetworkdiagnosis");

    private static boolean loadLib() {
        try {
            nativeLibrary.load();
            return true;
        } catch (Throwable e) {
            CLSLog.e(TAG, e.getMessage());
            return false;
        }
    }

    // Ping/DNS/MTR run in native code: report a failure instead of never completing the callback.
    private static boolean ensureNativeLibrary(DetectConfig config, String targetField) {
        if (loadLib()) {
            return true;
        }
        if (config.callback != null) {
            try {
                JSONObject o = new JSONObject();
                o.put(targetField, config.domain);
                o.put("errCode", NATIVE_LIBRARY_UNAVAILABLE);
                o.put("errMsg", "native diagnosis library unavailable");
                config.callback.onComplete(o);
            } catch (JSONException e) {
                CLSLog.printStackTrace(e);
            }
        }
        return false;
    }


    static boolean isCellularNetwork(Channel.ConnectionType ct) {
        return ct == ConnectionType.CONNECTION_2G || ct == ConnectionType.CONNECTION_3G || ct == ConnectionType.CONNECTION_4G || ct == ConnectionType.CONNECTION_5G || ct == ConnectionType.CONNECTION_UNKNOWN_CELLULAR;
    }

    private static void noNetworkCallback(DetectConfig config, ConnectionType defaultType, String errorMessage) {
        if (config.callback != null) {
            try {
                // The default network may still be connected, but none was selected for this probe.
                String none = Channel.stringConnectionType(ConnectionType.CONNECTION_NONE);
                JSONObject netInfo = new JSONObject();
                netInfo.put("defaultNet", Channel.stringConnectionType(defaultType));
                netInfo.put("usedNet", none);
                JSONObject o = new JSONObject();
                o.put("domain", config.domain);
                o.put("interface", none);
                o.put("netInfo", netInfo);
                if (config instanceof TcpPingConfig) {
                    o.put("port", ((TcpPingConfig) config).port);
                }
                o.put("errCode", -9004);
                o.put("errMsg", errorMessage);
                config.callback.onComplete(o);
            } catch (JSONException e) {
                CLSLog.printStackTrace(e);
            }
        }
    }

    private static synchronized void startTask() {
        if (!mInvited) {
            (new Thread(new Runnable() {
                public void run() {
                    while (true) {
                        DetectConfig config = Diagnosis.configQueue.poll();
                        if (config == null) {
                            Diagnosis.sleep(100);
                        } else {
                            try {
                                if (config instanceof TcpPingConfig) {
                                    TcpPingConfig tcpPingConfig = (TcpPingConfig) config;
                                    Diagnosis.startTcpPingInner(tcpPingConfig);
                                } else if (config instanceof PingConfig) {
                                    PingConfig pingConfig = (PingConfig) config;
                                    Diagnosis.statPingInner(pingConfig);
                                } else if (config instanceof DnsConfig) {
                                    DnsConfig dnsConfig = (DnsConfig) config;
                                    Diagnosis.statDnsInner(dnsConfig);
                                } else if (config instanceof HttpConfig) {
                                    HttpConfig httpConfig = (HttpConfig) config;
                                    Diagnosis.startHttpPingInner(httpConfig);
                                } else if (config instanceof MtrConfig) {
                                    MtrConfig mtrConfig = (MtrConfig) config;
                                    Diagnosis.startMtrInner(mtrConfig);
                                } else {
                                    CLSLog.d(Diagnosis.TAG, "detection config mismatch");
                                }
                            } catch (Throwable e) {
                                e.printStackTrace();
                            }
                        }
                    }
                }
            })).start();
            CLSLog.d(TAG, "start cls diagnosis task");
            mInvited = true;
        }
    }

    interface DetectionFunc {
        void detection(String taskId, String connectionType, Network network, JSONObject netInfo, Object config, long netId, String interfaceName);
    }

    private static void OverLayDetect(DetectionFunc func, String taskId, String connectionType, Network network, JSONObject netInfo, Object config, long netId, String interfaceName) {
        func.detection(taskId, connectionType, network, netInfo, config, netId, interfaceName);
    }


    @SuppressLint({"NewApi"})
    private static void startDetect(final DetectionFunc func, final DetectConfig config, String taskId) {
        try {
            Channel.ConnectivityManagerDelegate cmd = new Channel.ConnectivityManagerDelegate(Utils.getApplication().getApplicationContext());
            if (taskId == null || taskId.isEmpty()) {
                taskId = UUID.randomUUID().toString();
            }
            if (Build.VERSION.SDK_INT < 23) {
                Channel.NetworkState netState = cmd.getNetworkStateBak();
                Channel.ConnectionType ctype = Channel.getConnectionType(netState.isConnected(), netState.getNetworkType(), netState.getNetworkSubType());
                JSONObject netInfo = cmd.getNetInfoBak();
                OverLayDetect(func, taskId, Channel.stringConnectionType(ctype), null, netInfo, config, -1L, "");
            } else {
                Channel.NetworkState networkState = cmd.getNetworkState();
                ConnectionType defaultType = Channel.getConnectionType(networkState.isConnected(), networkState.getNetworkType(), networkState.getNetworkSubType());
                if (config.multiplePortsDetect && !isCellularNetwork(defaultType)) {
                    detectOnAvailableNetworks(func, taskId, config, cmd, defaultType);
                } else if (cmd.getDefaultNetId() == -1L) {
                    noNetworkCallback(config, defaultType, "current network NONE");
                } else {
                    Network network = cmd.getDefaultNetwork();
                    long netId = cmd.getDefaultNetId();
                    JSONObject netInfo = cmd.getNetInfo(network, netId);
                    netInfo.put("dns", cmd.getDnsServers(network));
                    OverLayDetect(func, taskId, Channel.stringConnectionType(defaultType), network, netInfo, config, netId, cmd.getInterfaceName(network));
                }
            }
        } catch (Throwable e) {
            CLSLog.e(TAG, "startDetect exception: " + e.getMessage());
        }
    }


    @SuppressLint({"NewApi"})
    static void detectOnAvailableNetworks(DetectionFunc func, String taskId, DetectConfig config,
                                          Channel.ConnectivityManagerDelegate cmd, ConnectionType defaultType) throws JSONException {
        Network[] networks = cmd.getAllNetworks();
        boolean detected = false;
        for (Network network : networks) {
            if (!cmd.hasInternetCapability(network)) {
                CLSLog.d(TAG, "not has internet capability");
                continue;
            }
            Channel.NetworkState state = cmd.getNetworkState(network);
            ConnectionType type = Channel.getConnectionType(state.isConnected(), state.getNetworkType(), state.getNetworkSubType());
            if (type != ConnectionType.CONNECTION_WIFI && type != ConnectionType.CONNECTION_VPN
                    && type != ConnectionType.CONNECTION_ETHERNET && !isCellularNetwork(type)) {
                continue;
            }
            long netId = type == ConnectionType.CONNECTION_WIFI ? -1L : Channel.networkToNetId(network);
            JSONObject netInfo = cmd.getNetInfo(network, netId);
            netInfo.put("dns", cmd.getDnsServers(network));
            OverLayDetect(func, taskId, Channel.stringConnectionType(type), network, netInfo, config, netId, cmd.getInterfaceName(network));
            detected = true;
        }
        if (!detected) {
            noNetworkCallback(config, defaultType, networks.length == 0 ? "NONE valid Network" : "all network are invalid");
        }
    }

    @SuppressLint({"NewApi"})
    public static void startPing(DetectConfig config) {
        configQueue.add(config);
    }

    @SuppressLint({"NewApi"})
    public static void startTcpPing(DetectConfig config) {
        configQueue.offer(config);
    }

    @SuppressLint({"NewApi"})
    public static void startHttpPing(DetectConfig config) {
        configQueue.add(config);
    }

    @SuppressLint({"NewApi"})
    public static void startMtr(DetectConfig config) {
        configQueue.add(config);
    }

    @SuppressLint({"NewApi"})
    public static void startDns(DetectConfig config) {
        configQueue.add(config);
    }

    @SuppressLint({"NewApi"})
    private static void startHttpPingInner(HttpConfig config) {
        config.domain = fixDomain(config.domain);
        startDetect(new DetectionFunc() {
            public void detection(String taskId, String connectionType, Network network, JSONObject netInfo, Object oConfig, long netId, String interfaceName) {
                HttpConfig config = (HttpConfig) oConfig;
                JSONObject res = new DetectHttpPing().doDetectHttpPing(taskId, connectionType, network, netInfo, config);
                config.callback.onComplete(res);
            }
        }, config, config.taskId);
    }

    @SuppressLint({"NewApi"})
    private static void startTcpPingInner(TcpPingConfig config) {
        config.domain = fixDomain(config.domain);
        startDetect(new DetectionFunc() {
            public void detection(String taskId, String connectionType, Network network, JSONObject netInfo, Object oConfig, long netId, String interfaceName) {
                TcpPingConfig config = (TcpPingConfig) oConfig;
                JSONObject res = new DetectTcpPing().doDetectTcpPing(taskId, connectionType, network, netInfo, config);
                config.callback.onComplete(res);
            }
        }, config, config.taskId);
    }

    /**
     * 安全释放 ParcelFileDescriptor 的兜底方法。
     *
     * 注意：如果 pfd 内部的 fd 已经/将会被别处（例如 Socket、native unique_fd、Os.close）关闭，
     * 那么这里必须优先 detachFd() 放弃所有权后再选择性 close，避免触发 fdsan double-close。
     * 目前该方法暂无调用点，保留仅作为将来兜底工具。
     */
    @SuppressWarnings("unused")
    private static void closeSocket(ParcelFileDescriptor pfd) {
        if (pfd == null) {
            return;
        }
        try {
            // 先 detach 卸掉 fdsan owner tag，再关闭 pfd（此时 pfd 内部已为 -1，close 不会真正关 fd，
            // 由 fd 的其他所有者负责关闭；如果没有其他所有者会导致泄漏，请调用方自行 close(detachFd())）
            pfd.detachFd();
            pfd.close();
        } catch (Throwable e) {
            CLSLog.e(TAG, "Failed to close socket: " + e.getMessage());
            CLSLog.printStackTrace(e);
        }
    }

    @SuppressLint({"NewApi"})
    static void statPingInner(PingConfig config) {
        if (ensureNativeLibrary(config, "host")) {
            config.domain = fixDomain(config.domain);
            startDetect(new DetectionFunc() {
                public void detection(String taskId, String connectionType, Network network, JSONObject netInfo, Object oConfig, long netId, String interfaceName) {
                    SocketBinder binder = null;
                    try {
                        // 如果提供了Network对象，创建binder（networkId由binder内部管理）
                        if (null != network) {
                            binder = new NetworkSocketBinder(network, interfaceName);
                        }
                        // 直接调用PingDetect，socket创建和绑定都在JNI层完成
                        String value = Diagnosis.PingDetect(
                                config.domain,
                                config.getSize(),
                                config.maxTimes,
                                config.timeout,
                                config.interval,
                                0,
                                binder
                        );
                        JSONObject resultJson = new JSONObject(value);
                        resultJson.put("netInfo", netInfo);
                        resultJson.put("interface", connectionType);
                        config.callback.onComplete(resultJson);
                    } catch (JSONException e) {
                        CLSLog.e(TAG, "Failed to parse ping result: " + e.getMessage());
                        CLSLog.printStackTrace(e);
                    } catch (Throwable e) {
                        // 兜底：捕获所有异常（包括 native 抛出的 Error/AssertionError），
                        // 避免探测线程因未捕获异常终止，导致后续任务无法消费
                        CLSLog.e(TAG, "Ping detection failed: " + e.getMessage());
                        CLSLog.printStackTrace(e);
                    } finally {
                        // 显式解引用 binder，帮助 GC 尽早回收其内部对 Network 的强引用
                        binder = null;
                    }
                }
            }, config, config.taskId);
        }
    }

    @SuppressLint({"NewApi"})
    static void statDnsInner(DnsConfig config) {
        if (ensureNativeLibrary(config, "domain")) {
            config.domain = fixDomain(config.domain);
            startDetect(new DetectionFunc() {
                public void detection(String taskId, String connectionType, Network network, JSONObject netInfo, Object oConfig, long netId, String interfaceName) {
                    DnsConfig config = (DnsConfig) oConfig;
                    if (null == config.type) {
                        config.type = "A";
                    }
                    Object dnsServers = null;
                    try {
                        if (null != config.server && !config.server.isEmpty()) {
                            dnsServers = Utils.parseDnsStringToJsonArray(config.server);
                        } else if (netInfo.has("dns")) {
                            String dnsString = netInfo.getString("dns");
                            dnsServers = Utils.parseDnsStringToJsonArray(dnsString);
                        }
                    } catch (JSONException e) {
                        CLSLog.e(TAG, "Failed to parse DNS servers: " + e.getMessage());
                        CLSLog.printStackTrace(e);
                    }

                    SocketBinder binder = null;
                    try {
                        // 如果提供了Network对象，创建binder（networkId由binder内部管理）
                        if (null != network) {
                            binder = new NetworkSocketBinder(network, interfaceName);
                        }
                        // 直接调用DnsDetect，socket创建和绑定都在JNI层完成
                        String value = Diagnosis.DnsDetect(
                                config.domain,
                                dnsServers,
                                config.timeout,
                                Objects.equals(config.type, "A") ? 2 : 3,// prefer: 2=IPv4 only, 0=IPv4优先
                                binder      // SocketBinder回调接口（可以为null，networkId由binder内部管理）
                        );

                        JSONObject resultJson = new JSONObject(value);
                        resultJson.put("netInfo", netInfo);
                        resultJson.put("interface", connectionType);
                        config.callback.onComplete(resultJson);
                    } catch (JSONException e) {
                        CLSLog.e(TAG, "Failed to parse DNS result: " + e.getMessage());
                        CLSLog.printStackTrace(e);
                    } catch (Throwable e) {
                        // 兜底：同 statPingInner，避免 native 侧异常导致探测线程终止
                        CLSLog.e(TAG, "DNS detection failed: " + e.getMessage());
                        CLSLog.printStackTrace(e);
                    } finally {
                        binder = null;
                    }
                }
            }, config, config.taskId);
        }
    }

    @SuppressLint({"NewApi"})
    static void startMtrInner(MtrConfig config) {
        if (ensureNativeLibrary(config, "host")) {
            config.domain = fixDomain(config.domain);
            startDetect(new DetectionFunc() {
                public void detection(String taskId, String connectionType, Network network, JSONObject netInfo, Object oConfig, long netId, String interfaceName) {
                    MtrConfig config = (MtrConfig) oConfig;
                    SocketBinder binder = null;
                    try {
                        // 如果提供了Network对象，创建binder（networkId由binder内部管理）
                        if (null != network) {
                            binder = new NetworkSocketBinder(network, interfaceName);
                        }
                        String[] protocols;
                        if (Objects.equals(config.protocol, "all")) {
                            protocols = new String[]{"udp", "icmp"};
                        } else {
                            protocols = new String[]{config.protocol};
                        }
                        for (String protocol : protocols) {
                            String value = Diagnosis.MtrDetect(
                                    config.domain,
                                    protocol,
                                    config.maxTtl,
                                    config.timeout,
                                    config.maxTimes,
                                    0,  // prefer: 0=IPv4优先
                                    connectionType,
                                    binder
                            );
                            JSONObject resultJson = new JSONObject(value);
                            resultJson.put("netInfo", netInfo);
                            resultJson.put("host", config.domain);
                            resultJson.put("max_paths", config.maxPaths);
                            resultJson.put("type", protocol);
                            // Early native failures (e.g. socket binding) can omit the interface.
                            if ((resultJson.optInt("errCode") != 0 || resultJson.optInt("bindFailed") != 0
                                    || resultJson.optBoolean("bindFailed"))
                                    && (resultJson.isNull("interface") || resultJson.optString("interface").isEmpty())) {
                                resultJson.put("interface", connectionType);
                            }
                            config.callback.onComplete(resultJson);

                        }
                    } catch (JSONException e) {
                        CLSLog.e(TAG, "Failed to parse MTR result: " + e.getMessage());
                        CLSLog.printStackTrace(e);
                    } catch (Throwable e) {
                        // 兜底：同 statPingInner，避免 native 侧异常导致探测线程终止
                        CLSLog.e(TAG, "MTR detection failed: " + e.getMessage());
                        CLSLog.printStackTrace(e);
                    } finally {
                        binder = null;
                    }
                }
            }, config, config.taskId);
        }
    }

    private static String fixDomain(String domain) {
        if (domain != null && domain.contains(":")) {
            String[] array = domain.split(":");
            if (array.length == 2) {
                return array[0];
            }
        }
        return domain;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            CLSLog.printStackTrace(e);
        }
    }
}

