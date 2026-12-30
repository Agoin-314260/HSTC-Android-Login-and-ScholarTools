package com.scholartools.mobile;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * 校园网 Panabit 出口/上网认证（rz1.hstc.edu.cn）。
 *
 * 与校园网 Dr.COM 认证（rz.hstc.edu.cn）是两套独立系统：账号相同、密码不同。
 * 只有这道认证通过，doh.scholar.work 等域名才不会被网关劫持到 rz1 登录页，VPN 分流才能用。
 *
 * 协议（从页面 portal.js / panabit.js / crypto.js 还原）：
 *   1. GET  /api?route=portal&action=load_portal_conf&device=mobile 取 policy.auth1、wlanuserip
 *   2. POST /api?route=webauth&action=user_login&auth_type=...&username=...&password=...
 *      password 用 AES-ECB 零填充（密钥 Panabit@1024_key）后转十六进制；表单体 u8name=账号
 *   3. 返回 JSON：code=0 成功，其余为失败（msg 为 GBK 编码的提示）
 */
public final class PanabitLogin {

    public static final int STATUS_SUCCESS = 1;
    public static final int STATUS_FAILED = 2;

    public static final class Result {
        public final int status;
        public final String message;

        Result(int status, String message) {
            this.status = status;
            this.message = message;
        }
    }

    private static final String TAG = "ScholarPanabit";
    private static final String BASE = "http://rz1.hstc.edu.cn";
    private static final String AES_KEY = "Panabit@1024_key";
    private static final String UA = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private static final Pattern AUTH1 = Pattern.compile("\"auth1\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern WLAN_IP = Pattern.compile("\"wlanuserip\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern CODE = Pattern.compile("\"code\"\\s*:\\s*(-?\\d+)");
    private static final Pattern MSG = Pattern.compile("\"msg\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    private PanabitLogin() {
    }

    public static Result login(Context context, String account, String password) {
        ConnectivityManager cm = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return new Result(STATUS_FAILED, "系统网络服务不可用");
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final Network[] found = new Network[1];
        final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                found[0] = network;
                latch.countDown();
            }

            @Override
            public void onUnavailable() {
                latch.countDown();
            }
        };
        NetworkRequest request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
        try {
            // 不要求 VALIDATED：未认证的 WiFi 也要能拿到
            cm.requestNetwork(request, callback, 5000);
            latch.await(5500, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            // 超时或申请失败按未连接 WiFi 处理
        }
        if (found[0] == null) {
            try {
                cm.unregisterNetworkCallback(callback);
            } catch (Exception ignored) {
            }
            return new Result(STATUS_FAILED, "未检测到已连接的 WiFi，请先连接校园网 WiFi");
        }
        Network previous = cm.getBoundNetworkForProcess();
        try {
            cm.bindProcessToNetwork(found[0]);
            try {
                return doLogin(found[0], account, password);
            } catch (SocketTimeoutException e) {
                return new Result(STATUS_FAILED, "请求超时，请确认已连接校园网 WiFi 后重试");
            } catch (IOException e) {
                return new Result(STATUS_FAILED, "无法连接认证网关 rz1.hstc.edu.cn：" + e.getMessage());
            } catch (Exception e) {
                return new Result(STATUS_FAILED, "认证异常：" + e.getMessage());
            }
        } finally {
            try {
                cm.bindProcessToNetwork(previous);
            } catch (Exception ignored) {
            }
            try {
                cm.unregisterNetworkCallback(callback);
            } catch (Exception ignored) {
            }
        }
    }

    private static Result doLogin(Network network, String account, String password) throws Exception {
        // 0. 依次访问明文 HTTP 页面，从网关 302 的 Location 里拿到本机会话参数（wlanuserip/clientmac/vlan）；
        //    某个地址连接被重置/超时（例如 doh.scholar.work 关闭 80 端口）就换下一个继续探测
        String[] probes = {
                "http://doh.scholar.work/",
                "http://connect.rom.miui.com/generate_204",
                "http://www.msftconnecttest.com/connecttest.txt",
                "http://captive.apple.com/hotspot-detect.html"
        };
        String wlanIp = "";
        String clientMac = "";
        String vlan = "";
        boolean foundRedirect = false;
        boolean anyResponse = false;
        for (String probeUrl : probes) {
            try {
                HttpURLConnection c = (HttpURLConnection) network.openConnection(new URL(probeUrl));
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(5000);
                c.setReadTimeout(5000);
                c.setRequestProperty("User-Agent", UA);
                int st = c.getResponseCode();
                String loc = c.getHeaderField("Location");
                c.disconnect();
                anyResponse = true;
                if (loc != null && st >= 300 && st < 400) {
                    String ip = queryParam(loc, "wlanuserip");
                    String mac = queryParam(loc, "clientmac");
                    if (!ip.isEmpty() && !mac.isEmpty()) {
                        wlanIp = ip;
                        clientMac = mac;
                        vlan = queryParam(loc, "vlan");
                        foundRedirect = true;
                        break;
                    }
                    // 有跳转但没带会话参数（可能是别的跳转），继续试下一个探测地址
                    continue;
                }
                // 正常响应（200/204 等）：未被网关拦截，说明已通过认证
                break;
            } catch (Exception e) {
                Log.i(TAG, "probe failed " + probeUrl + ": " + e.getMessage());
            }
        }
        Log.i(TAG, "redirect params ip=" + wlanIp + " mac=" + clientMac + " vlan=" + vlan);
        if (!foundRedirect) {
            if (anyResponse) {
                // 没有出现网关 302 跳转（或缺少会话参数）：说明当前已通过认证，
                // 直接返回成功，避免用空 MAC 重复登录反而把已有会话顶掉
                return new Result(STATUS_SUCCESS, "已在线，无需重复登录");
            }
            return new Result(STATUS_FAILED, "无法访问认证检测页，请确认已连接校园网 WiFi 后重试");
        }

        // 1. 读取认证策略：认证方式（auth1）与网关识别到的来源 IP
        String conf = httpGet(network, BASE + "/api?route=portal&action=load_portal_conf"
                + "&ip=" + urlEncode(wlanIp) + "&vlan=" + urlEncode(vlan)
                + "&mac=" + urlEncode(clientMac) + "&device=mobile");
        Log.i(TAG, "conf=" + conf);
        String authType = "panabit";
        Matcher ma = AUTH1.matcher(conf);
        if (ma.find() && !ma.group(1).isEmpty()) {
            authType = ma.group(1);
        }
        if (wlanIp.isEmpty()) {
            Matcher mi = WLAN_IP.matcher(conf);
            if (mi.find()) {
                wlanIp = mi.group(1);
            }
        }

        // 2. 提交认证
        String encPwd = paAesEncode(password);
        String query = "/api?route=webauth&action=user_login"
                + "&auth_type=" + urlEncode(authType)
                + "&ip=" + urlEncode(wlanIp)
                + "&mac=" + urlEncode(clientMac)
                + "&code="
                + "&username=" + urlEncode(account)
                + "&password=" + urlEncode(encPwd)
                + "&remember_me=0";
        String resp = httpPost(network, BASE + query, "u8name=" + urlEncode(account));
        Log.i(TAG, "login resp=" + resp);

        // 3. 解析结果（msg 为 GBK 编码）
        int code = Integer.MIN_VALUE;
        Matcher mc = CODE.matcher(resp);
        if (mc.find()) {
            code = Integer.parseInt(mc.group(1));
        }
        String msg = "";
        Matcher mm = MSG.matcher(resp);
        if (mm.find()) {
            msg = unescape(mm.group(1));
        }
        if (code == 0) {
            return new Result(STATUS_SUCCESS, msg.isEmpty() ? "VPN 认证成功" : "VPN 认证成功（" + msg + "）");
        }
        if (msg.contains("NEXIST")) {
            return new Result(STATUS_FAILED, "账号不存在（NEXIST）");
        }
        if (msg.isEmpty()) {
            return new Result(STATUS_FAILED, "认证失败（code " + code + "）");
        }
        return new Result(STATUS_FAILED, msg);
    }

    /** 与页面 crypto.js 的 pa_aes_encode 一致：AES-ECB、零填充、十六进制小写输出 */
    private static String paAesEncode(String plain) throws Exception {
        byte[] in = plain.getBytes(StandardCharsets.UTF_8);
        if (in.length == 0) {
            return "";
        }
        int pad = (16 - in.length % 16) % 16;
        byte[] data = new byte[in.length + pad];
        System.arraycopy(in, 0, data, 0, in.length);
        Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(AES_KEY.getBytes(StandardCharsets.UTF_8), "AES"));
        byte[] out = cipher.doFinal(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : out) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String httpGet(Network network, String url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) network.openConnection(new URL(url));
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Referer", BASE + "/");
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = readGbk(in);
        conn.disconnect();
        return body;
    }

    private static String httpPost(Network network, String url, String formBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) network.openConnection(new URL(url));
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Referer", BASE + "/");
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=GB2312");
        OutputStream os = conn.getOutputStream();
        os.write(formBody.getBytes(StandardCharsets.UTF_8));
        os.close();
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = readGbk(in);
        conn.disconnect();
        return body;
    }

    private static String readGbk(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toString(Charset.forName("GBK").name());
        } finally {
            in.close();
        }
    }

    private static String queryParam(String url, String name) {
        Matcher m = Pattern.compile("[?&]" + Pattern.quote(name) + "=([^&#]*)").matcher(url);
        if (!m.find()) {
            return "";
        }
        try {
            return URLDecoder.decode(m.group(1), "UTF-8");
        } catch (Exception e) {
            return m.group(1);
        }
    }

    private static String unescape(String s) {
        return s.replace("\\/", "/").replace("\\\"", "\"").replace("\\\\", "\\");
    }
}
