package com.tencentcloudapi.cls.android;

import com.tencentcloudapi.cls.android.producer.util.AuthUtils;

public class Credential {
    private String secretId;
    private String secretKey;
    private String token;
    /**
     * 弱鉴权（免密）账号 ID，与 secretId + secretKey 二选一填写。
     * 两者同时填写时以 secretId + secretKey 为准（走强鉴权），uin 被忽略。
     */
    private String uin;
    private Updater updater;

    public Credential() {
    }

    public Credential(String secretId, String secretKey) {
        this(secretId, secretKey, "");
    }

    public Credential(String secretId, String secretKey, String token) {
        this.secretId = secretId;
        this.secretKey = secretKey;
        this.token = token;
    }

    public Credential(String secretId, String secretKey, String token, Updater updater) {
        this.secretId = secretId;
        this.secretKey = secretKey;
        this.token = token;
        this.updater = updater;
    }

    /**
     * 构造弱鉴权（免密）凭证：无需 secretId / secretKey，仅凭账号 uin 上报。
     * 前置条件：目标主题需开启「匿名上传」中的「API/SDK 上传日志」，否则服务端返回 401。
     *
     * @param uin 账号 uin，纯数字字符串
     * @return Credential
     */
    public static Credential withUin(String uin) {
        Credential credential = new Credential();
        credential.setUin(uin);
        return credential;
    }

    public String getUin() {
        return uin;
    }

    public void setUin(String uin) {
        this.uin = AuthUtils.requireValidUin(uin);
    }

    public Updater getUpdater() {
        return updater;
    }

    public void setUpdater(Updater updater) {
        this.updater = updater;
    }

    public String getSecretId() {
        tryUpdate();
        return this.secretId;
    }

    public void setSecretId(String secretId) {
        this.secretId = secretId;
    }

    public String getSecretKey() {
        tryUpdate();
        return this.secretKey;
    }

    public void setSecretKey(String secretKey) {
        this.secretKey = secretKey;
    }

    public String getToken() {
        tryUpdate();
        return this.token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    private void tryUpdate() {
        if (updater == null) {
            return;
        }
        try {
            updater.update(this);
        } catch (Exception e) {
            // wrap as RuntimeException to keep API consistent
            throw new RuntimeException(e);
        }
    }

    public interface Updater {
        void update(Credential credential) throws Exception;
    }
}

