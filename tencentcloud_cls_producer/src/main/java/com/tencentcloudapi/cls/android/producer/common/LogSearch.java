package com.tencentcloudapi.cls.android.producer.common;

import com.tencentcloudapi.cls.android.BuildConfig;
import com.tencentcloudapi.cls.android.producer.AsyncProducerConfig;
import com.tencentcloudapi.cls.android.producer.http.client.Sender;
import com.tencentcloudapi.cls.android.producer.http.comm.HttpMethod;
import com.tencentcloudapi.cls.android.producer.request.SearchLogRequest;
import com.tencentcloudapi.cls.android.producer.response.SearchLogResponse;
import com.tencentcloudapi.cls.android.producer.util.QcloudClsSignature;

import java.io.UnsupportedEncodingException;
import java.util.HashMap;


public class LogSearch {
    public static SearchLogResponse searchLogs(AsyncProducerConfig producerConfig, SearchLogRequest request) throws LogException {
        if (producerConfig.isWeakAuth()) {
            // 弱鉴权（免密）仅支持日志上报，检索仍需云 API 签名
            throw new LogException(ErrorCodes.WEAK_AUTH_NOT_SUPPORTED, "search log requires secretId and secretKey");
        }
        HashMap<String, String> headParameter = new HashMap<>(2);
        headParameter.put(Constants.CONST_CONTENT_TYPE, Constants.CONST_JSON);
        headParameter.put(Constants.CONST_HOST, producerConfig.getHostName());

        String signature;
        try {
            signature = QcloudClsSignature.buildSignature(producerConfig.getSecretId(), producerConfig.getSecretKey(), HttpMethod.GET.toString(), Constants.SEARCH_LOG_RESOURCE_URI, new HashMap<>(0), headParameter, 300000);
        } catch (UnsupportedEncodingException e) {
            throw new LogException(ErrorCodes.ENCODING_EXCEPTION, e.getMessage());
        }
        headParameter.put(Constants.CONST_AUTHORIZATION, signature);

        if (!producerConfig.getSecretToken().isEmpty()) {
            headParameter.put("X-Cls-Token", producerConfig.getSecretToken());
        }

        headParameter.put("android-sdk-version", BuildConfig.SDK_VERSION);

        String endPointUrl = producerConfig.getHttpType() + producerConfig.getHostName()+ Constants.SEARCH_LOG_RESOURCE_URI;
        SearchLogResponse response;
        try {
            response = Sender.doGet(request, endPointUrl, headParameter);
        } catch (Exception e) {
            e.printStackTrace();
            throw new LogException(ErrorCodes.SendFailed, e.getMessage());
        }
        return response;
    }
}
